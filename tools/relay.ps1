#Requires -Version 5.1
<#
  TCP relay: local <Listen>  ->  <Target>:<Port>
  Purpose: the iPhone is on the USB-tether subnet (172.20.10.x) while the
  head unit / phone is on the Wi-Fi LAN (192.168.0.x). This relay lets the
  iPhone open http://<PC tether IP>:8899 and reach the phone's transfer page
  without changing any Wi-Fi settings.

  Usage:
    powershell -ExecutionPolicy Bypass -File tools\relay.ps1 -Target 192.168.0.114
#>
param(
    [string]$Target = '192.168.0.114',
    [int]$Port = 8899,
    [int]$Listen = 8899
)

$ErrorActionPreference = 'Stop'

Add-Type -TypeDefinition @'
using System;
using System.Net;
using System.Net.Sockets;
using System.Threading;

public static class XrRelay
{
    public static void Start(int listenPort, string host, int port)
    {
        var listener = new TcpListener(IPAddress.Any, listenPort);
        listener.Start();
        while (true)
        {
            TcpClient client = listener.AcceptTcpClient();
            var t = new Thread(() => Handle(client, host, port));
            t.IsBackground = true;
            t.Start();
        }
    }

    private static void Handle(TcpClient client, string host, int port)
    {
        TcpClient upstream = null;
        try
        {
            upstream = new TcpClient();
            upstream.Connect(host, port);
            NetworkStream a = client.GetStream();
            NetworkStream b = upstream.GetStream();
            var t = new Thread(() => Pump(a, b));
            t.IsBackground = true;
            t.Start();
            Pump(b, a);
        }
        catch { }
        finally
        {
            try { client.Close(); } catch { }
            try { if (upstream != null) upstream.Close(); } catch { }
        }
    }

    private static void Pump(NetworkStream from, NetworkStream to)
    {
        var buf = new byte[65536];
        try
        {
            int n;
            while ((n = from.Read(buf, 0, buf.Length)) > 0)
            {
                to.Write(buf, 0, n);
                to.Flush();
            }
        }
        catch { }
        finally
        {
            try { to.Close(); } catch { }
        }
    }
}
'@

Write-Host "relay listening on 0.0.0.0:$Listen  ->  ${Target}:${Port}"
[XrRelay]::Start($Listen, $Target, $Port)
