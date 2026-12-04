#requires -Version 7.3
param(
    [string]$BaseUrl = 'http://127.0.0.1:8081',
    [switch]$WaitForTimeout
)

$ErrorActionPreference = 'Stop'
Set-Location (Join-Path $PSScriptRoot '..')

function Invoke-CityHub {
    param([string]$Path, [string]$Method = 'Get', [hashtable]$Body, [string]$Token)

    $options = @{ Uri = "$BaseUrl$Path"; Method = $Method; TimeoutSec = 8 }
    if ($Body) {
        $options.ContentType = 'application/json'
        $options.Body = $Body | ConvertTo-Json -Compress
    }
    if ($Token) { $options.Headers = @{ authorization = $Token } }
    Invoke-RestMethod @options
}

function Get-DemoToken {
    param([string]$Phone)

    $issued = Invoke-CityHub -Path "/user/code?phone=$Phone" -Method Post
    if (!$issued.success) { throw $issued.errorMsg }
    $code = docker compose exec -T redis redis-cli --raw GET "login:code:$Phone"
    if ($LASTEXITCODE -ne 0 -or !$code) { throw 'Cannot read the local demo code' }
    $login = Invoke-CityHub -Path '/user/login' -Method Post -Body @{ phone = $Phone; code = "$code".Trim() }
    if (!$login.success -or !$login.data) { throw "Login failed: $($login.errorMsg)" }
    $login.data
}

function Wait-OrderStatus {
    param([string]$OrderId, [string]$Token, [int]$Expected, [int]$TimeoutSeconds)

    $deadline = [DateTime]::UtcNow.AddSeconds($TimeoutSeconds)
    do {
        $details = Invoke-CityHub -Path "/voucher-order/$OrderId" -Token $Token
        if ($details.success -and $details.data.status -eq $Expected) { return $details.data }
        Start-Sleep -Milliseconds 400
    } while ([DateTime]::UtcNow -lt $deadline)
    throw "Order $OrderId did not reach status $Expected"
}

$buyer = Get-DemoToken '13800138010'
$other = Get-DemoToken '13800138011'
$buyerId = (Invoke-CityHub -Path '/user/me' -Token $buyer).data.id
$voucher = Invoke-CityHub -Path '/voucher/seckill' -Method Post -Body @{
    shopId = 1
    title = 'Local order smoke test'
    payValue = 200
    actualValue = 500
    type = 1
    stock = 2
    beginTime = (Get-Date).AddMinutes(-1).ToString('yyyy-MM-ddTHH:mm:ss')
    endTime = (Get-Date).AddHours(1).ToString('yyyy-MM-ddTHH:mm:ss')
}
if (!$voucher.success) { throw "Voucher creation failed: $($voucher.errorMsg)" }
$voucherId = $voucher.data

$order = Invoke-CityHub -Path "/voucher-order/seckill/$voucherId" -Method Post -Token $buyer
if (!$order.success -or $order.data -isnot [string]) {
    throw "Order acceptance failed or ID is not a string: $($order.errorMsg)"
}
$orderId = $order.data
$details = Wait-OrderStatus $orderId $buyer 1 20
if ($details.id -cne $orderId) { throw 'Order detail changed the order ID' }

$replay = '{"id":' + $orderId + ',"userId":' + $buyerId + ',"voucherId":' + $voucherId + '}'
$published = docker compose exec -T broker sh mqadmin sendMessage -n nameserver:9876 -t seckill-order-topic -p $replay 2>&1
if ($LASTEXITCODE -ne 0 -or "$published" -notmatch 'SEND_OK') {
    throw "Could not replay the order message: $published"
}
Start-Sleep -Seconds 2
$stock = docker compose exec -T -e MYSQL_PWD=cityhub_dev mysql mysql -N -s -u cityhub dingping -e "SELECT stock FROM tb_seckill_voucher WHERE voucher_id=$voucherId"
if ($LASTEXITCODE -ne 0 -or "$stock".Trim() -ne '1') { throw "Unexpected DB stock after replay: $stock" }

$duplicate = Invoke-CityHub -Path "/voucher-order/seckill/$voucherId" -Method Post -Token $buyer
$foreignOrder = Invoke-CityHub -Path "/voucher-order/$orderId" -Token $other
$foreignPay = Invoke-CityHub -Path "/voucher-order/pay/callback/$orderId" -Method Post -Token $other
if ($duplicate.success -or $foreignOrder.success -or $foreignPay.success) {
    throw 'Duplicate reservation or cross-account read/payment unexpectedly succeeded'
}
$payment = Invoke-CityHub -Path "/voucher-order/pay/callback/$orderId" -Method Post -Token $buyer
if (!$payment.success) { throw $payment.errorMsg }
$null = Wait-OrderStatus $orderId $buyer 2 5
Write-Output "PASS async order, MQ replay, duplicate reservation, account isolation and simulated payment ($orderId)"

if ($WaitForTimeout) {
    $unpaid = Invoke-CityHub -Path "/voucher-order/seckill/$voucherId" -Method Post -Token $other
    if (!$unpaid.success) { throw $unpaid.errorMsg }
    $null = Wait-OrderStatus $unpaid.data $other 4 90
    $null = Wait-OrderStatus $orderId $buyer 2 5
    Write-Output "PASS delayed timeout closes the unpaid order and leaves the paid order in status 2 ($($unpaid.data))"
}

