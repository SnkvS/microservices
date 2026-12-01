#requires -Version 7.0
param([switch]$SkipBuild)
$ErrorActionPreference='Stop'
. (Join-Path $PSScriptRoot 'oauth.ps1')
$repository=Split-Path -Parent $PSScriptRoot
$project='microservices-security-'+[Guid]::NewGuid().ToString('N').Substring(0,8)
$composeArgs=@('compose','-p',$project,'-f',(Join-Path $repository 'compose.testing.yaml'),'-f',(Join-Path $repository 'compose.monitoring-testing.yaml'),'-f',(Join-Path $repository 'compose.security-testing.yaml'))
$work=Join-Path $repository "output/module-8/$project"
New-Item -ItemType Directory -Force -Path $work | Out-Null
$checks=[Collections.Generic.List[string]]::new()
$resourceIds=[Collections.Generic.List[long]]::new()
$storageIds=[Collections.Generic.List[long]]::new()
$urls=@{}
$oauth=@{}
function Compose([string[]]$Arguments) {
    $result=& docker @composeArgs @Arguments
    if($LASTEXITCODE -ne 0){throw "Compose failed: $($Arguments -join ' ')"}
    return $result
}
function Port([string]$Service,[int]$Port) {return [int]((Compose @('port',$Service,"$Port") | Select-Object -First 1).Trim() -split ':')[-1]}
function Check([string]$Name,[scriptblock]$Body) {& $Body;$checks.Add($Name);Write-Host "PASS: $Name"}
function Await([string]$Name,[scriptblock]$Body,[int]$Seconds=180) {
    $deadline=[DateTime]::UtcNow.AddSeconds($Seconds);$last='not ready'
    do {try {& $Body;$checks.Add($Name);Write-Host "PASS: $Name";return}catch{$last=$_.Exception.Message};Start-Sleep -Milliseconds 750}while([DateTime]::UtcNow -lt $deadline)
    throw "Timed out: ${Name}: $last"
}
function Headers([string]$Role) {
    if($Role -eq 'none'){return @{}}
    if($Role -eq 'invalid'){return @{Authorization='Bearer not-a-jwt'}}
    $parameters=$oauth[$Role]
    return Get-ApiAuthorizationHeader @parameters
}
function Request([string]$Service,[string]$Path,[string]$Role='admin',[string]$Method='GET',[object]$Body=$null,[string]$File='',[string]$Out='',[string]$Trace='') {
    $headers=Headers $Role
    if($Trace){$headers['X-Trace-ID']=$Trace}
    $arguments=@{Uri=$urls[$Service]+$Path;Method=$Method;Headers=$headers;SkipHttpErrorCheck=$true;TimeoutSec=30}
    if($null -ne $Body){$arguments.Body=$Body;$arguments.ContentType='application/json'}
    if($File){$arguments.InFile=$File;$arguments.ContentType='audio/mpeg'}
    if($Out){$arguments.OutFile=$Out;$arguments.PassThru=$true}
    return Invoke-WebRequest @arguments
}
function Status($Response,[int]$Expected) {if([int]$Response.StatusCode -ne $Expected){throw "Expected HTTP $Expected, got $($Response.StatusCode)"}}
function StorageSnapshot { $r=Request 'gateway' '/storages';Status $r 200;return (($r.Content | ConvertFrom-Json | Sort-Object id) | ConvertTo-Json -Depth 10 -Compress) }
function ResourceCount {return ((Compose @('exec','-T','resource-db','psql','-U','resources','-d','resources','-At','-c','SELECT COUNT(*) FROM resources')) | Out-String).Trim()}
try {
    Push-Location $repository
    $up=@('up','-d','--scale','song-service=2');if(!$SkipBuild){$up+='--build'}
    Compose $up | Out-Host
    foreach($entry in @(@('gateway','api-gateway',8082),@('storage','storage-service',8084),@('resource','resource-service',8080),@('song','song-service',8081),@('processor','resource-processor',8083))) {
        $urls[$entry[0]]="http://127.0.0.1:$(Port $entry[1] $entry[2])"
    }
    $provider="http://127.0.0.1:$(Port 'keycloak' 8080)"
    foreach($role in @('admin','user','unassigned')) {$oauth[$role]=@{TokenUri="$provider/realms/microservices/protocol/openid-connect/token";ClientId="api-$role";ClientSecret="testing-api-$role-secret"}}
    Await 'real provider tokens route ADMIN and USER to the Storage catalog' {
        Status (Request 'gateway' '/storages' 'admin') 200;Status (Request 'gateway' '/storages' 'user') 200
    }
    foreach($method in @('GET','POST','DELETE')) {
        Check "Gateway $method without a JWT is 401 with a Bearer challenge" {
            $r=Request 'gateway' '/storages' 'none' $method
            Status $r 401;if($r.Headers['WWW-Authenticate'] -notcontains 'Bearer'){throw 'Missing Bearer challenge'}
            if(($r.Content | ConvertFrom-Json).errorCode -ne '401'){throw 'Missing generic error envelope'}
        }
    }
    Check 'tampered-format JWT is 401 and a valid unassigned JWT is 403' {
        Status (Request 'gateway' '/storages' 'invalid') 401;Status (Request 'gateway' '/storages' 'unassigned') 403
    }
    $before=StorageSnapshot
    foreach($method in @('POST','DELETE')) {
        Check "USER $method is 403 and leaves Storage state unchanged" {
            $path=if($method -eq 'DELETE'){'/storages?id=1'}else{'/storages'}
            Status (Request 'gateway' $path 'user' $method '{"storageType":"STAGING","bucket":"resources-staging","path":"/rejected"}') 403
            if((StorageSnapshot) -ne $before){throw 'Rejected request modified the catalog'}
        }
    }
    Check 'ADMIN creates a Storage definition, USER reads it, ADMIN deletes it' {
        $body=@{storageType='STAGING';bucket='resources-staging';path='/security-'+[Guid]::NewGuid().ToString('N')} | ConvertTo-Json
        $created=Request 'gateway' '/storages' 'admin' 'POST' $body;Status $created 200
        $id=[long](($created.Content | ConvertFrom-Json).id);$storageIds.Add($id)
        $read=Request 'gateway' '/storages' 'user';Status $read 200
        if($id -notin @($read.Content | ConvertFrom-Json).id){throw 'USER did not see ADMIN-created definition'}
        Status (Request 'gateway' "/storages?id=$id" 'admin' 'DELETE') 200
    }
    foreach($entry in @(@('storage','/storages'),@('resource','/resources/999999999'),@('song','/songs/999999999'),@('processor','/actuator/env'))) {
        Check "direct $($entry[0]) access cannot bypass JWT validation" {
            Status (Request $entry[0] $entry[1] 'none') 401;Status (Request $entry[0] $entry[1] 'invalid') 401
        }
    }
    $recording=Join-Path $repository 'resource-service/src/test/resources/mp3/valid.mp3'
    Check 'direct backend USER writes are forbidden before business handlers' {
        Status (Request 'storage' '/storages' 'user' 'POST' '{"storageType":"STAGING","bucket":"resources-staging","path":"/rejected-direct"}') 403
        Status (Request 'resource' '/resources' 'user' 'POST' $null $recording) 403
        Status (Request 'song' '/songs' 'user' 'POST' '{"id":999999999,"name":"Denied","artist":"Denied","album":"Denied","duration":"00:07","year":"2025"}') 403
        Status (Request 'processor' '/actuator/env' 'user' 'POST' '{}') 403
        if((StorageSnapshot) -ne $before -or (ResourceCount) -ne '0'){throw 'Rejected direct write changed data'}
    }
    Check 'denied calls retain their supplied trace ID' {
        $r=Request 'gateway' '/resources' 'none' 'POST' $null $recording '' 'security-denied-42';Status $r 401
        if($r.Headers['X-Trace-ID'] -notcontains 'security-denied-42'){throw 'Denied call lost its trace ID'}
    }
    $trace='security-upload-'+[Guid]::NewGuid().ToString('N')
    $uploaded=Request 'gateway' '/resources' 'admin' 'POST' $null $recording '' $trace;Status $uploaded 200
    $resource=[long](($uploaded.Content | ConvertFrom-Json).id);$resourceIds.Add($resource)
    Await 'ADMIN upload completes asynchronous metadata and promotion with service credentials' {
        $row=(Compose @('exec','-T','resource-db','psql','-U','resources','-d','resources','-At','-c',"SELECT state || ':' || (cleanup_source_key IS NULL)::text FROM resources WHERE id=$resource") | Out-String).Trim()
        if($row -ne 'PERMANENT:true'){throw 'Promotion incomplete'}
        $song=Request 'gateway' "/songs/$resource" 'user';Status $song 200
        if(($song.Content | ConvertFrom-Json).name -ne 'Test Title'){throw 'Metadata changed'}
    }
    Check 'USER downloads exact original recording bytes and cannot delete it' {
        $download=Join-Path $work 'download.mp3';Status (Request 'gateway' "/resources/$resource" 'user' 'GET' $null '' $download) 200
        if((Get-FileHash $download).Hash -ne (Get-FileHash $recording).Hash){throw 'Download changed'}
        Status (Request 'gateway' "/resources?id=$resource" 'user' 'DELETE') 403
        Status (Request 'gateway' "/resources/$resource" 'user') 200
    }
    $elastic="http://127.0.0.1:$(Port 'elasticsearch' 9200)"
    Await 'one upload trace spans all five services and both authenticated message hops' {
        $query=@{size=200;query=@{term=@{'traceId.keyword'=$trace}}} | ConvertTo-Json -Depth 8
        $result=Invoke-RestMethod "$elastic/microservices-logs/_search" -Method Post -ContentType application/json -Body $query
        $services=@($result.hits.hits._source.service | Sort-Object -Unique)
        foreach($service in @('api-gateway','resource-service','resource-processor','song-service','storage-service')) {if($service -notin $services){throw "Missing $service trace"}}
        if(!@($result.hits.hits._source | Where-Object {$_.service -eq 'resource-service' -and $_.message -eq "Completed resource event $resource"}).Count){throw 'Final completion hop missing'}
        $result | ConvertTo-Json -Depth 35 | Set-Content (Join-Path $work 'upload-trace.json')
    }
    Check 'mixed concurrent ADMIN reads and USER uploads retain role boundaries' {
        $count=ResourceCount;$client=[Net.Http.HttpClient]::new();$client.Timeout=[TimeSpan]::FromSeconds(30);$pending=@()
        try {
            foreach($i in 1..8) {
                $role=if($i%2){'admin'}else{'user'};$method=if($i%2){'GET'}else{'POST'};$path=if($i%2){'/storages'}else{'/resources'}
                $request=[Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($method),$urls.gateway+$path)
                $parameters=$oauth[$role]
                $request.Headers.Authorization=[Net.Http.Headers.AuthenticationHeaderValue]::new('Bearer',(Get-ApiAccessToken @parameters))
                if($method -eq 'POST'){$request.Content=[Net.Http.ByteArrayContent]::new([IO.File]::ReadAllBytes($recording));$request.Content.Headers.ContentType=[Net.Http.Headers.MediaTypeHeaderValue]::new('audio/mpeg')}
                $pending+=@{Task=$client.SendAsync($request);Request=$request;Expected=$(if($i%2){200}else{403})}
            }
            foreach($entry in $pending) {$response=$entry.Task.GetAwaiter().GetResult();try {if([int]$response.StatusCode -ne $entry.Expected){throw 'Concurrent role crossed'}}finally{$response.Dispose();$entry.Request.Dispose()}}
            if((ResourceCount) -ne $count){throw 'Concurrent USER uploads wrote records'}
        } finally {$client.Dispose()}
    }
    Check 'all existing application health and metrics remain available without JWT' {
        foreach($service in @('gateway','storage','resource','song','processor')) {
            Status (Request $service '/actuator/health' 'none') 200
            $metrics=Request $service '/actuator/prometheus' 'none';Status $metrics 200
            if($metrics.Content -notmatch 'jvm_memory_used_bytes'){throw "Missing JVM metrics for $service"}
        }
    }
    $prometheus="http://127.0.0.1:$(Port 'prometheus' 9090)"
    Await 'all six monitored jobs and both Song replicas remain healthy with security enabled' {
        $targets=(Invoke-RestMethod "$prometheus/api/v1/targets").data.activeTargets
        $healthy=@($targets | Where-Object health -eq 'up')
        if(@($healthy.labels.job | Sort-Object -Unique).Count -ne 6 -or @($healthy | Where-Object {$_.labels.job -eq 'song-service'}).Count -ne 2){throw 'Scrape target missing'}
    }
    $pkce=& python (Join-Path $PSScriptRoot 'verify-module-8-pkce.py') --provider-url $provider --gateway-url $urls.gateway
    $pkce | Set-Content (Join-Path $work 'pkce-results.json')
    if($LASTEXITCODE -ne 0){throw 'Human authorization-code/PKCE verification failed; see pkce-results.json'}
    $checks.Add('human ADMIN and USER login through authorization-code/PKCE with actual API role enforcement')
    Check 'ADMIN deletes the recording and its metadata after the secured workflow' {
        Status (Request 'gateway' "/resources?id=$resource" 'admin' 'DELETE') 200
        Status (Request 'gateway' "/resources/$resource" 'user') 404;Status (Request 'gateway' "/songs/$resource" 'user') 404
    }
    $log=(Compose @('logs','--no-color') | Out-String)
    Check 'application logs do not contain raw bearer JWTs' {if($log -match 'Bearer eyJ[A-Za-z0-9_-]+\.'){throw 'Bearer JWT found in logs'}}
    @{project=$project;completedUtc=[DateTime]::UtcNow.ToString('o');checks=@($checks);traceId=$trace;recordingSha256=(Get-FileHash $recording).Hash} | ConvertTo-Json -Depth 8 | Set-Content (Join-Path $work 'results.json')
    Write-Host "Module 8 verification passed. Evidence: $work"
} finally {
    try {Compose @('logs','--no-color') | Set-Content (Join-Path $work 'services.log')}
    finally {& docker @composeArgs down --volumes --remove-orphans | Out-Host;Pop-Location}
}
