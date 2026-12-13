#Requires -Version 5.1
<#
The unauthenticated transfer service is intended for a trusted local network.
The former public-tunnel helper is retired until authenticated TLS access is implemented.
#>
[CmdletBinding()]
param(
    [string]$Target = '192.168.0.114',
    [int]$Port = 8899,
    [ValidateSet('auto', 'cloudflare', 'serveo')]
    [string]$Provider = 'auto'
)
Write-Error '公网隧道已停用：当前互传服务只用于可信局域网。请在设备传输页开启服务后，从同一局域网访问其地址。'
exit 2
