# Calls the Studio Pro MCP server: initialize, then each request in mcp_req.json; writes raw responses to mcp_out.txt
$ErrorActionPreference = 'Stop'
$dir = Split-Path -Parent $MyInvocation.MyCommand.Path
$url = 'http://127.0.0.1:7782/mcp/'
$out = Join-Path $dir 'mcp_out.txt'
$log = New-Object System.Collections.Generic.List[string]
function Post($body, $sid) {
  $h = @{ 'Accept' = 'application/json, text/event-stream' }
  if ($sid) { $h['Mcp-Session-Id'] = $sid }
  $bytes = [System.Text.Encoding]::UTF8.GetBytes($body)
  $r = Invoke-WebRequest -Uri $url -Method Post -Headers $h -ContentType 'application/json; charset=utf-8' -Body $bytes -UseBasicParsing -TimeoutSec 600
  $c = $r.Content
  if ($c -is [byte[]]) { $c = [System.Text.Encoding]::UTF8.GetString($c) }
  else { $c = [System.Text.Encoding]::UTF8.GetString([System.Text.Encoding]::GetEncoding(28591).GetBytes($c)) }
  return @{ status = $r.StatusCode; sid = $r.Headers['Mcp-Session-Id']; body = $c }
}
try {
  $init = '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"claude-test","version":"1.0"}}}'
  $r = Post $init $null
  $sid = $r.sid
  $log.Add("### initialize status=$($r.status) session=$sid"); $log.Add($r.body)
  try { $null = Post '{"jsonrpc":"2.0","method":"notifications/initialized"}' $sid } catch { $log.Add("initialized notify: $($_.Exception.Message)") }
  $reqs = Get-Content (Join-Path $dir 'mcp_req.json') -Raw -Encoding UTF8 | ConvertFrom-Json
  $id = 10
  foreach ($q in $reqs) {
    $id++
    $body = @{ jsonrpc = '2.0'; id = $id; method = $q.method; params = $q.params } | ConvertTo-Json -Depth 50 -Compress
    $log.Add("### $($q.method) $($q.params.name)")
    try { $rr = Post $body $sid; $log.Add("status=$($rr.status)"); $log.Add($rr.body) }
    catch { $log.Add("ERROR: $($_.Exception.Message)"); if ($_.ErrorDetails) { $log.Add($_.ErrorDetails.Message) } }
  }
} catch {
  $log.Add("FATAL: $($_.Exception.Message)")
  if ($_.ErrorDetails) { $log.Add($_.ErrorDetails.Message) }
}
[System.IO.File]::WriteAllLines($out, $log, (New-Object System.Text.UTF8Encoding($false)))
