$script:ApiAccessTokens=@{}
function Get-ApiAccessToken {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)][string]$TokenUri,
        [Parameter(Mandatory)][string]$ClientId,
        [Parameter(Mandatory)][string]$ClientSecret
    )
    $digest=[Convert]::ToHexString([Security.Cryptography.SHA256]::HashData([Text.Encoding]::UTF8.GetBytes($ClientSecret)))
    $key="$TokenUri|$ClientId|$digest"
    $cached=$script:ApiAccessTokens[$key]
    if($cached -and [DateTime]::UtcNow -lt $cached.RenewAfter) {return [string]$cached.Token}
    $response=Invoke-RestMethod -Uri $TokenUri -Method Post -ContentType 'application/x-www-form-urlencoded' -TimeoutSec 10 -Body @{
        grant_type='client_credentials';client_id=$ClientId;client_secret=$ClientSecret
    }
    if([string]::IsNullOrWhiteSpace($response.access_token)) {throw 'OAuth provider did not return an access token'}
    $script:ApiAccessTokens[$key]=@{Token=[string]$response.access_token;RenewAfter=[DateTime]::UtcNow.AddSeconds([Math]::Max(1,[long]$response.expires_in-30))}
    return [string]$response.access_token
}
function Get-ApiAuthorizationHeader {
    [CmdletBinding()]
    param(
        [Parameter(Mandatory)][string]$TokenUri,
        [Parameter(Mandatory)][string]$ClientId,
        [Parameter(Mandatory)][string]$ClientSecret
    )
    return @{Authorization='Bearer '+(Get-ApiAccessToken @PSBoundParameters)}
}
