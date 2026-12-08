<#
.SYNOPSIS
    以 request id 查詢 ticket-service、kb-service、notification-service、ai-assist-service、dashboard-service 的 log（architecture.md 4.2）。
.DESCRIPTION
    對每個服務的 log Volume 啟動一個唯讀、不連網路、用完即移除的臨時容器（使用該服務的映像檔），
    搜尋一般層與重要層（含已輪替的舊檔）。服務容器停止時也能查詢。
    結束代碼：0 找到紀錄；1 全部讀取成功但查無紀錄；2 參數錯誤或有部分 log 讀取失敗。
.EXAMPLE
    powershell -ExecutionPolicy Bypass -File .\scripts\find-log.ps1 3f2a9c1e-0000-4000-8000-123456789abc
#>
param(
    [Parameter(Position = 0)]
    [string]$RequestId
)

$ErrorActionPreference = 'Continue'

# 先驗證格式才使用（與服務端的合法值相同），避免任意內容被帶進指令
if ($RequestId -cnotmatch '\A[A-Za-z0-9_-]{1,64}\z') {
    Write-Warning '請提供合法的 request id（1-64 個英數字、- 或 _），例如：.\scripts\find-log.ps1 abc-123'
    exit 2
}

$targets = @(
    @{ Service = 'ticket-service'; Volume = 'smart-ticket-ticket-logs'; Image = 'smart-ticket/ticket-service:local' },
    @{ Service = 'kb-service'; Volume = 'smart-ticket-kb-logs'; Image = 'smart-ticket/kb-service:local' },
    @{ Service = 'notification-service'; Volume = 'smart-ticket-notification-logs'; Image = 'smart-ticket/notification-service:local' },
    @{ Service = 'ai-assist-service'; Volume = 'smart-ticket-ai-assist-logs'; Image = 'smart-ticket/ai-assist-service:local' },
    @{ Service = 'dashboard-service'; Volume = 'smart-ticket-dashboard-logs'; Image = 'smart-ticket/dashboard-service:local' }
)
$tierNames = @{ general = '一般層'; important = '重要層' }

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    Write-Warning '找不到 docker 指令，請確認已安裝 Docker Desktop。查詢未執行。'
    exit 2
}
$null = docker version --format '{{.Server.Version}}' 2>&1
if ($LASTEXITCODE -ne 0) {
    Write-Warning '無法連線到 Docker，請確認 Docker Desktop 已啟動。查詢未執行。'
    exit 2
}

# 在容器內執行的搜尋程式。只能使用 ASCII；以 base64 傳入，避開 PowerShell 5.1 的引號與編碼問題。
# 輸出每行加前綴：F: 檔名、L: log 內容、S: 狀態，log 內容因此不會被誤認為其他種類。
$search = @'
id=$1
cd "/logs/$2" && [ -r . ] && [ -x . ] || exit 3
attempt=0
while :; do
    attempt=$((attempt + 1))
    before=$(ls -i) || exit 3
    : > /tmp/result
    failed=0
    count=0
    for tier in general important; do
        files=$(ls | grep -E "^$tier\.[0-9]{4}-[0-9]{2}-[0-9]{2}\.[0-9]+\.log$" | sort -t. -k2,2 -k3,3n)
        if [ -e $tier.log ]; then files="$files $tier.log"; fi
        for file in $files; do
            count=$((count + 1))
            # A record starts with a timestamp line; the id is the first [...] after the level.
            # Following lines without that header (stack trace) belong to the same record.
            awk -v id="$id" -v name="$file" -v tier="$tier" '
                /^[0-9][0-9][0-9][0-9]-[0-9][0-9]-[0-9][0-9]T[0-9:.]+(Z|[+-][0-9:]+) +(TRACE|DEBUG|INFO|WARN|ERROR) \[[A-Za-z0-9_-]*\] / {
                    match($0, /\[[A-Za-z0-9_-]*\]/)
                    found = substr($0, RSTART + 1, RLENGTH - 2)
                    matched = (("x" found) == ("x" id))
                    if (matched) {
                        if (!shown) { print "F:" tier "/" name; shown = 1 }
                        print "S:record " tier
                    }
                }
                matched { print "L:" $0 }
            ' "$file" >> /tmp/result || failed=1
        done
    done
    # Search again if files were rotated or removed while reading.
    after=$(ls -i) || exit 3
    if [ "$before" = "$after" ]; then break; fi
    if [ $attempt -ge 3 ]; then failed=1; break; fi
done
cat /tmp/result
if [ $count -eq 0 ]; then exit 5; fi
if [ $failed -ne 0 ]; then exit 4; fi
exit 0
'@
$encoded = [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes($search.Replace("`r", '')))

$found = 0
$incomplete = $false

$volumes = @(docker volume ls --quiet)
if ($LASTEXITCODE -ne 0) {
    Write-Warning '無法列出 Docker Volume。查詢未執行。'
    exit 2
}

foreach ($target in $targets) {
    # 每輪重設，避免本輪執行失敗時沿用上一個服務的結果
    $service = $target.Service
    $output = @()
    $exitCode = $null
    $records = @{ general = 0; important = 0 }
    $errors = @()

    try {
        # 必須先確認存在：docker run 掛載不存在的 Volume 時會自動建立空的，會被誤認為查無紀錄
        if ($volumes -cnotcontains $target.Volume) {
            Write-Warning "[$service] 找不到 log Volume $($target.Volume)（服務尚未以目前的 docker-compose.yml 啟動過？）。這個服務未查詢。"
            $incomplete = $true
            continue
        }
        if (-not (docker image ls --quiet $target.Image)) {
            Write-Warning "[$service] 找不到映像檔 $($target.Image)，請先執行 docker compose build $service。這個服務未查詢。"
            $incomplete = $true
            continue
        }

        # 容器輸出是 UTF-8；讀取期間讓 PowerShell 以 UTF-8 解碼
        $previousEncoding = [Console]::OutputEncoding
        try {
            [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding($false)
            $global:LASTEXITCODE = $null
            $output = @(docker run --rm --pull never --network none --volume "$($target.Volume):/logs:ro" `
                    --entrypoint sh $target.Image -c 'echo $0 | base64 -d > /tmp/find.sh && sh /tmp/find.sh $1 $2' `
                    $encoded $RequestId $service 2>&1)
            $exitCode = $LASTEXITCODE
        }
        finally {
            [Console]::OutputEncoding = $previousEncoding
        }

        foreach ($item in $output) {
            if ($item -is [System.Management.Automation.ErrorRecord]) {
                $errors += $item.ToString()
                continue
            }
            $line = [string]$item
            if ($line.StartsWith('L:')) {
                Write-Output $line.Substring(2)
            }
            elseif ($line.StartsWith('F:')) {
                $tier, $file = $line.Substring(2).Split('/')
                Write-Output ''
                Write-Output "===== [$service] $($tierNames[$tier]) $file ====="
            }
            elseif ($line.StartsWith('S:record ')) {
                $records[$line.Substring(9)]++
                $found++
            }
        }

        if ($exitCode -eq 0) {
            Write-Output ''
            Write-Output "[$service] 一般層 $($records.general) 筆、重要層 $($records.important) 筆"
        }
        else {
            $incomplete = $true
            $why = switch ($exitCode) {
                3 { "無法讀取 log 目錄 $service（服務尚未以目前版本啟動過？）" }
                4 { '部分 log 檔讀取失敗（或查詢期間持續輪替）' }
                5 { '沒有任何 log 檔' }
                default { "查詢用的臨時容器執行失敗（結束代碼 $exitCode）" }
            }
            Write-Warning "[$service] $why，這個服務的查詢結果不完整。"
            $errors | ForEach-Object { Write-Warning "[$service] $_" }
        }
    }
    catch {
        $incomplete = $true
        Write-Warning "[$service] 查詢時發生錯誤，這個服務的查詢結果不完整：$($_.Exception.Message)"
    }
}

Write-Output ''
if ($incomplete) {
    Write-Warning "查詢不完整（見上方訊息），已找到 $found 筆；不能據此判定查無紀錄。"
    exit 2
}
if ($found -eq 0) {
    Write-Output "查無 request id [$RequestId] 的紀錄。超過保留天數或大小上限的紀錄已刪除，無法查到。"
    exit 1
}
Write-Output "共 $found 筆。重要紀錄在一般層與重要層各有一份，內容相同屬正常；超過 30 天後只剩重要層。"
exit 0
