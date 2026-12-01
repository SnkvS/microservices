"""Headless OAuth protocol verification for the owned disposable Keycloak realm.
Credentials below belong only to compose.testing.yaml; no tokens/codes are printed.
"""
import argparse
import base64
import hashlib
import html
import http.cookiejar
import json
import re
import secrets
import urllib.error
import urllib.parse
import urllib.request

class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self,req,fp,code,msg,headers,newurl):
        return None

def send(opener,url,data=None,headers=None):
    request=urllib.request.Request(url,data=data,headers=headers or {})
    try:
        with opener.open(request,timeout=15) as response:
            return response.status,response.headers,response.read()
    except urllib.error.HTTPError as response:
        return response.code,response.headers,response.read()

def token_for_human(provider,username,password):
    # Browsers treat loopback as a trustworthy origin for Secure cookies. urllib
    # does not; allow that browser behavior only for this disposable loopback jar.
    assert urllib.parse.urlsplit(provider).hostname=='127.0.0.1','Verification provider must be loopback'
    policy=http.cookiejar.DefaultCookiePolicy(secure_protocols=('https','wss','http'))
    opener=urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar(policy)),NoRedirect())
    verifier=secrets.token_urlsafe(48)
    challenge=base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).decode().rstrip('=')
    state=secrets.token_hex(16)
    callback='http://127.0.0.1:8090/callback'
    realm=provider+'/realms/microservices/protocol/openid-connect/'
    parameters={'client_id':'microservices-postman','response_type':'code','scope':'openid','redirect_uri':callback,
                'state':state,'code_challenge':challenge,'code_challenge_method':'S256'}
    status,headers,body=send(opener,realm+'auth?'+urllib.parse.urlencode(parameters))
    assert status==200,'Authorization endpoint did not show its login form'
    forms=re.findall(r'<form\b[^>]*>',body.decode(),re.I)
    form=next((f for f in forms if re.search(r'id=[\"\']kc-form-login[\"\']',f)),None)
    assert form,'Expected Keycloak password login form'
    action=html.unescape(re.search(r'action=[\"\']([^\"\']+)',form).group(1))
    parsed=urllib.parse.urlsplit(action)
    assert parsed.path.startswith('/realms/microservices/login-actions/'),'Unexpected form action'
    # The disposable realm advertises its internal issuer; use its mapped host port for transport.
    action=provider+parsed.path+('?' + parsed.query if parsed.query else '')
    payload=urllib.parse.urlencode({'username':username,'password':password,'credentialId':''}).encode()
    status,headers,body=send(opener,action,payload,{'Content-Type':'application/x-www-form-urlencoded'})
    assert status in (302,303),'Human login did not return an authorization code'
    location=urllib.parse.urlsplit(headers.get('Location',''))
    expected=urllib.parse.urlsplit(callback)
    assert (location.scheme,location.netloc,location.path)==(expected.scheme,expected.netloc,expected.path),'Unexpected authorization callback'
    query=urllib.parse.parse_qs(location.query)
    assert query.get('state')==[state] and query.get('code'),'Missing/mismatched OAuth state or code'
    payload=urllib.parse.urlencode({'grant_type':'authorization_code','client_id':'microservices-postman',
            'redirect_uri':callback,'code':query['code'][0],'code_verifier':verifier}).encode()
    status,headers,body=send(opener,realm+'token',payload,{'Content-Type':'application/x-www-form-urlencoded'})
    assert status==200,'PKCE code exchange failed'
    token=json.loads(body)['access_token']
    claims=json.loads(base64.urlsafe_b64decode(token.split('.')[1]+'='*(-len(token.split('.')[1])%4)))
    return token,claims

def verify(provider,gateway):
    admin,admin_claims=token_for_human(provider,'app-admin','testing-human-admin-password')
    user,user_claims=token_for_human(provider,'app-user','testing-human-user-password')
    assert 'ADMIN' in admin_claims.get('realm_access',{}).get('roles',[]),'Human ADMIN role missing'
    assert 'USER' in user_claims.get('realm_access',{}).get('roles',[]),'Human USER role missing'
    opener=urllib.request.build_opener()
    def call(method,path,token,body=None):
        request=urllib.request.Request(gateway+path,method=method,
                data=json.dumps(body).encode() if body is not None else None,
                headers={'Authorization':'Bearer '+token,'Content-Type':'application/json'})
        try:
            with opener.open(request,timeout=15) as response:return response.status,json.load(response)
        except urllib.error.HTTPError as response:return response.code,json.load(response)
    status,original=call('GET','/storages',user);assert status==200,'Human USER read rejected'
    body={'storageType':'STAGING','bucket':'resources-staging','path':'/pkce-'+secrets.token_hex(12)}
    owned=None
    try:
        status,response=call('POST','/storages',admin,body);assert status==200,'Human ADMIN write rejected'
        owned=response['id']
        status,current=call('GET','/storages',user);assert status==200 and owned in [x['id'] for x in current]
        assert call('POST','/storages',user,{**body,'path':body['path']+'-rejected'})[0]==403,'Human USER write accepted'
        assert call('DELETE','/storages?id='+str(owned),user)[0]==403,'Human USER delete accepted'
        assert call('GET','/storages',user)[1]==current,'Rejected human operation changed state'
    finally:
        if owned is not None:assert call('DELETE','/storages?id='+str(owned),admin)[0]==200,'Human ADMIN cleanup rejected'
    status,final=call('GET','/storages',user)
    assert status==200 and sorted(final,key=lambda r:r['id'])==sorted(original,key=lambda r:r['id']),'PKCE check left catalog changes'
    return {'flow':'authorization_code','pkce':'S256','humanAdmin':['GET 200','POST 200','DELETE 200'],
            'humanUser':['GET 200','POST 403','DELETE 403'],'stateUnchangedAfterDeniedWrites':True}

if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('--provider-url',required=True);parser.add_argument('--gateway-url',required=True)
    args=parser.parse_args()
    try:print(json.dumps(verify(args.provider_url,args.gateway_url)))
    except Exception as failure:
        print(json.dumps({'error':'Human PKCE verification failed','type':type(failure).__name__,
                          'detail':str(failure) if isinstance(failure,AssertionError) else 'Protocol or transport error'}))
        raise SystemExit(1)
