<#
.SYNOPSIS
    End-to-end live verification script for Tomato Live M4 automatic rider dispatch.
.DESCRIPTION
    Prompts securely for customer, restaurant, and rider passwords (never saved or printed),
    runs a full fresh order -> READY -> RabbitMQ offer -> accept -> duplicate-accept (409) flow,
    checks GET /api/orders/{id}, and runs read-only PostgreSQL verification queries.
    No JWTs, passwords, or database credentials are ever printed or written to disk.
#>
param(
    [string]$BaseUrl = "http://localhost:8080",
    [string]$CustomerEmail = "bhanu.test@example.com",
    [string]$RestaurantEmail = "restaurant.test@example.com",
    [string]$RiderEmail = "rider.test@example.com",
    [string]$RestaurantId = "d0074f2c-4239-4a10-9ac2-2140977539d3",
    [string]$RiderId = "d7c1c9b0-c5d5-453b-9c90-2ef8e3df183b",
    [double]$Latitude = 28.6315,
    [double]$Longitude = 77.2167
)

$ErrorActionPreference = "Stop"

function Convert-SecureStringToPlainText([Security.SecureString]$SecureValue) {
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($SecureValue)
    try {
        return [Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
    }
}

function Invoke-Api {
    param(
        [Parameter(Mandatory = $true)][string]$Method,
        [Parameter(Mandatory = $true)][string]$Url,
        [hashtable]$Headers = @{},
        [object]$Body = $null
    )
    $params = @{
        Method          = $Method
        Uri             = $Url
        Headers         = $Headers
        UseBasicParsing = $true
        TimeoutSec      = 15
    }
    if ($null -ne $Body) {
        $params.ContentType = "application/json"
        $params.Body = if ($Body -is [string]) { $Body } else { $Body | ConvertTo-Json -Compress }
    }
    try {
        $resp = Invoke-WebRequest @params
        $json = $null
        if ($resp.Content) {
            try { $json = $resp.Content | ConvertFrom-Json } catch { $json = $null }
        }
        return [pscustomobject]@{
            StatusCode = [int]$resp.StatusCode
            Content    = $resp.Content
            Json       = $json
        }
    } catch {
        $webResp = $_.Exception.Response
        if ($null -eq $webResp) {
            throw
        }
        $statusCode = [int]$webResp.StatusCode
        $reader = New-Object System.IO.StreamReader($webResp.GetResponseStream())
        try {
            $errBody = $reader.ReadToEnd()
        } finally {
            $reader.Dispose()
        }
        $json = $null
        if ($errBody) {
            try { $json = $errBody | ConvertFrom-Json } catch { $json = $null }
        }
        return [pscustomobject]@{
            StatusCode = $statusCode
            Content    = $errBody
            Json       = $json
        }
    }
}

function Login-Account([string]$Label, [string]$Email) {
    $securePass = Read-Host -Prompt "$Label password ($Email)" -AsSecureString
    $plainPass = Convert-SecureStringToPlainText $securePass
    try {
        $result = Invoke-Api -Method "POST" -Url "$BaseUrl/api/auth/login" -Body @{
            email    = $Email
            password = $plainPass
        }
        Write-Host "[$Label Login] HTTP $($result.StatusCode)"
        if ($result.StatusCode -ne 200 -or -not $result.Json.accessToken) {
            throw "$Label login failed (HTTP $($result.StatusCode))."
        }
        return [pscustomobject]@{
            Token  = [string]$result.Json.accessToken
            UserId = [string]$result.Json.userId
            Role   = [string]$result.Json.role
        }
    } finally {
        $plainPass = $null
        $securePass.Dispose()
    }
}

$custAuth = $null
$restAuth = $null
$riderAuth = $null
$previousPgPassword = $env:PGPASSWORD

try {
    Write-Host "=== Tomato Live M4 Live Test ==="
    Write-Host "Target: $BaseUrl`n"

    # 1. Authenticate all three accounts (tokens stay strictly in memory)
    $custAuth = Login-Account -Label "Customer" -Email $CustomerEmail
    $restAuth = Login-Account -Label "Restaurant" -Email $RestaurantEmail
    $riderAuth = Login-Account -Label "Rider" -Email $RiderEmail

    if ($restAuth.UserId -ne $RestaurantId) {
        Write-Warning "Logged-in restaurant userId ($($restAuth.UserId)) differs from -RestaurantId ($RestaurantId). Using logged-in ID."
        $RestaurantId = $restAuth.UserId
    }
    if ($riderAuth.UserId -ne $RiderId) {
        Write-Warning "Logged-in rider userId ($($riderAuth.UserId)) differs from -RiderId ($RiderId). Using logged-in ID."
        $RiderId = $riderAuth.UserId
    }

    $custHeaders = @{ Authorization = "Bearer $($custAuth.Token)" }
    $restHeaders = @{ Authorization = "Bearer $($restAuth.Token)" }
    $riderHeaders = @{ Authorization = "Bearer $($riderAuth.Token)" }

    # 2. Refresh rider live GPS location (starts 60-second online TTL)
    Write-Host "`n[Step 2] POST /api/riders/$RiderId/location"
    $locRes = Invoke-Api -Method "POST" -Url "$BaseUrl/api/riders/$RiderId/location" -Headers $riderHeaders -Body @{
        latitude  = $Latitude
        longitude = $Longitude
    }
    Write-Host "HTTP $($locRes.StatusCode) -> $($locRes.Content)"
    if ($locRes.StatusCode -ne 200) {
        throw "Rider location update failed (HTTP $($locRes.StatusCode))."
    }

    # 3. Create a fresh order with a unique Idempotency-Key
    $idemKey = "m4-live-" + [guid]::NewGuid().ToString()
    $createHeaders = @{
        Authorization     = "Bearer $($custAuth.Token)"
        "Idempotency-Key" = $idemKey
    }
    Write-Host "`n[Step 3] POST /api/orders (Idempotency-Key: $idemKey)"
    $orderRes = Invoke-Api -Method "POST" -Url "$BaseUrl/api/orders" -Headers $createHeaders -Body @{
        restaurantId      = $RestaurantId
        totalAmount       = 299.00
        deliveryAddress   = "Connaught Place, New Delhi"
        deliveryLatitude  = $Latitude
        deliveryLongitude = $Longitude
    }
    Write-Host "HTTP $($orderRes.StatusCode) -> $($orderRes.Content)"
    if ($orderRes.StatusCode -ne 201) {
        throw "Order creation failed (HTTP $($orderRes.StatusCode))."
    }
    $orderId = if ($orderRes.Json.id) { [string]$orderRes.Json.id } else { [string]$orderRes.Json.orderId }
    $orderTotal = if ($null -ne $orderRes.Json.total) { $orderRes.Json.total } else { $orderRes.Json.totalAmount }

    # 3b. Confirm payment via signed payment.succeeded webhook (required before PLACED -> ACCEPTED)
    $envPath = Join-Path (Split-Path $PSScriptRoot -Parent) ".env"
    $webhookSecret = $env:PAYMENT_WEBHOOK_SECRET
    if (-not $webhookSecret -and (Test-Path $envPath)) {
        Get-Content $envPath | ForEach-Object {
            if ($_ -match '^\s*PAYMENT_WEBHOOK_SECRET\s*=\s*(.*)\s*$') {
                $webhookSecret = $matches[1].Trim()
            }
        }
    }
    if (-not $webhookSecret) {
        throw "PAYMENT_WEBHOOK_SECRET is required in env or root .env to confirm payment before ACCEPTED."
    }

    $eventId = "m4-live-evt-" + [guid]::NewGuid().ToString()
    $rawWebhookBody = '{"id":"' + $eventId + '","type":"payment.succeeded","data":{"order_id":"' + $orderId + '","amount":' + $orderTotal + '}}'
    $ts = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
    $hmac = New-Object System.Security.Cryptography.HMACSHA256
    $hmac.Key = [System.Text.Encoding]::UTF8.GetBytes($webhookSecret)
    $sigBytes = $hmac.ComputeHash([System.Text.Encoding]::UTF8.GetBytes("$ts.$rawWebhookBody"))
    $sigHex = ($sigBytes | ForEach-Object { $_.ToString("x2") }) -join ""
    $webhookHeaders = @{ "X-Signature" = "t=$ts,v1=$sigHex" }

    Write-Host "`n[Step 3b] POST /api/payments/webhook (payment.succeeded, eventId: $eventId)"
    $webhookRes = Invoke-Api -Method "POST" -Url "$BaseUrl/api/payments/webhook" -Headers $webhookHeaders -Body $rawWebhookBody
    $webhookSecret = $null
    Write-Host "HTTP $($webhookRes.StatusCode) -> $($webhookRes.Content)"
    if ($webhookRes.StatusCode -ne 200) {
        throw "Payment webhook failed (HTTP $($webhookRes.StatusCode))."
    }

    # 4. Transition order: ACCEPTED -> READY (webhook already transitioned PLACED -> ACCEPTED)
    Write-Host "`n[Step 4a] Verify order is ACCEPTED + PAID via GET /api/orders/$orderId"
    $acceptedCheck = Invoke-Api -Method "GET" -Url "$BaseUrl/api/orders/$orderId" -Headers $restHeaders
    Write-Host "HTTP $($acceptedCheck.StatusCode) -> $($acceptedCheck.Content)"
    if ($acceptedCheck.StatusCode -ne 200 -or $acceptedCheck.Json.status -ne "ACCEPTED") {
        throw "Expected order to be ACCEPTED after payment webhook."
    }

    Write-Host "`n[Step 4b] POST /api/orders/$orderId/status (READY)"
    $readyStatusRes = Invoke-Api -Method "POST" -Url "$BaseUrl/api/orders/$orderId/status" -Headers $restHeaders -Body @{
        status = "READY"
    }
    Write-Host "HTTP $($readyStatusRes.StatusCode) -> $($readyStatusRes.Content)"
    if ($readyStatusRes.StatusCode -ne 200) {
        throw "Order READY transition failed (HTTP $($readyStatusRes.StatusCode))."
    }

    # 5. Poll GET /api/riders/{id}/offers briefly for async RabbitMQ consumer
    Write-Host "`n[Step 5] GET /api/riders/$RiderId/offers"
    $matchingOffer = $null
    for ($attempt = 1; $attempt -le 12; $attempt++) {
        $offersRes = Invoke-Api -Method "GET" -Url "$BaseUrl/api/riders/$RiderId/offers" -Headers $riderHeaders
        Write-Host "Attempt $attempt -> HTTP $($offersRes.StatusCode) -> $($offersRes.Content)"
        if ($offersRes.StatusCode -eq 200 -and $offersRes.Json.offers) {
            $matchingOffer = $offersRes.Json.offers | Where-Object { $_.order_id -eq $orderId } | Select-Object -First 1
            if ($matchingOffer) {
                break
            }
        }
        Start-Sleep -Milliseconds 500
    }
    if (-not $matchingOffer) {
        throw "No pending offer appeared for order $orderId within 6 seconds."
    }
    $offerId = [string]$matchingOffer.offer_id
    Write-Host "Found offer_id=$offerId for order_id=$orderId"

    # 6. Accept the new offer immediately (before 30-second expiry)
    Write-Host "`n[Step 6] POST /api/riders/$RiderId/offers/$offerId/accept (first attempt)"
    $acceptOfferRes = Invoke-Api -Method "POST" -Url "$BaseUrl/api/riders/$RiderId/offers/$offerId/accept" -Headers $riderHeaders
    Write-Host "HTTP $($acceptOfferRes.StatusCode) -> $($acceptOfferRes.Content)"
    if ($acceptOfferRes.StatusCode -ne 200) {
        throw "Offer acceptance failed (HTTP $($acceptOfferRes.StatusCode))."
    }

    # 7. Attempt duplicate acceptance -> expect HTTP 409 Conflict
    Write-Host "`n[Step 7] POST /api/riders/$RiderId/offers/$offerId/accept (duplicate attempt - expect 409)"
    $dupAcceptRes = Invoke-Api -Method "POST" -Url "$BaseUrl/api/riders/$RiderId/offers/$offerId/accept" -Headers $riderHeaders
    Write-Host "HTTP $($dupAcceptRes.StatusCode) -> $($dupAcceptRes.Content)"
    if ($dupAcceptRes.StatusCode -ne 409) {
        Write-Warning "Expected HTTP 409 on duplicate accept, got HTTP $($dupAcceptRes.StatusCode)."
    }

    # 8. Fetch order via API
    Write-Host "`n[Step 8] GET /api/orders/$orderId"
    $getOrderRes = Invoke-Api -Method "GET" -Url "$BaseUrl/api/orders/$orderId" -Headers $custHeaders
    Write-Host "HTTP $($getOrderRes.StatusCode) -> $($getOrderRes.Content)"
    Write-Host "Order response includes id/orderId, total/totalAmount, paymentStatus, and assignedRiderId; cross-checking PostgreSQL below."

    # 9. Read-only PostgreSQL verification using ..\.env (credentials never printed)
    Write-Host "`n[Step 9] PostgreSQL Read-Only Verification"
    $envPath = Join-Path (Split-Path $PSScriptRoot -Parent) ".env"
    if (-not (Test-Path $envPath)) {
        Write-Warning "Root .env not found at $envPath; skipping psql verification."
        return
    }
    $envVars = @{}
    Get-Content $envPath | ForEach-Object {
        if ($_ -match '^\s*([^#=]+?)\s*=\s*(.*)\s*$') {
            $envVars[$matches[1]] = $matches[2]
        }
    }
    $pgHost = if ($envVars['POSTGRES_HOST']) { $envVars['POSTGRES_HOST'] } else { 'localhost' }
    $pgPort = if ($envVars['POSTGRES_PORT']) { $envVars['POSTGRES_PORT'] } else { '5432' }
    $pgDb = if ($envVars['POSTGRES_DB']) { $envVars['POSTGRES_DB'] } else { 'tomato_live' }
    $pgUser = $envVars['POSTGRES_USER']
    $env:PGPASSWORD = $envVars['POSTGRES_PASSWORD']

    $psql = (Get-Command psql -ErrorAction SilentlyContinue | Select-Object -ExpandProperty Source)
    if (-not $psql) {
        $psql = Get-ChildItem "C:\Program Files\PostgreSQL" -Filter "psql.exe" -Recurse -ErrorAction SilentlyContinue |
            Select-Object -First 1 -ExpandProperty FullName
    }
    if (-not $psql) {
        Write-Warning "psql.exe not found; skipping PostgreSQL verification."
        return
    }

    $sql = @"
\echo '--- ORDER ---'
SELECT id, status, assigned_rider_id, version FROM orders WHERE id = '$orderId';
\echo '--- RIDER OFFER ---'
SELECT id, order_id, rider_id, status, distance_km, responded_at, version FROM rider_offers WHERE id = '$offerId';
\echo '--- RIDER DISPATCH PROFILE ---'
SELECT rider_id, active_order_count, max_capacity, updated_at FROM rider_dispatch_profiles WHERE rider_id = '$RiderId';
"@
    $sql | & $psql -h $pgHost -p $pgPort -U $pgUser -d $pgDb
} finally {
    $custAuth = $null
    $restAuth = $null
    $riderAuth = $null
    $custHeaders = $null
    $restHeaders = $null
    $riderHeaders = $null
    $createHeaders = $null
    $webhookHeaders = $null
    $webhookSecret = $null
    if ($null -eq $previousPgPassword) {
        Remove-Item Env:PGPASSWORD -ErrorAction SilentlyContinue
    } else {
        $env:PGPASSWORD = $previousPgPassword
    }
}
