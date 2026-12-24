<#
.SYNOPSIS
    Safe local live verification script for POST /api/orders/{id}/cancel (Tomato Live).

.DESCRIPTION
    Windows PowerShell 5.1 compatible script that:
      1. Prompts securely for the customer password via Read-Host -AsSecureString.
      2. Authenticates via POST /api/auth/login without printing or saving the password or JWT.
      3. Verifies order ownership and PLACED status via GET /api/orders/{id}.
      4. Verifies PLACED and payment_status=PENDING via a read-only PostgreSQL query
         (because OrderResponse does not currently expose paymentStatus).
      5. Calls POST /api/orders/{id}/cancel once and asserts HTTP 200, CANCELLED,
         PENDING, and alreadyCancelled=false.
      6. Repeats POST /api/orders/{id}/cancel and asserts HTTP 200, CANCELLED,
         alreadyCancelled=true, expiredOfferCount=0, and capacityReleased=false.
      7. Prints safe response fields only (never passwords, JWTs, headers, or raw auth bodies).
      8. Runs read-only PostgreSQL verification after both calls and checks that unrelated
         orders, offers, and rider capacities were not changed.

.USAGE
    From the project root in Windows PowerShell 5.1:
        .\backend\test-order-cancellation.ps1

    Optional overrides:
        .\backend\test-order-cancellation.ps1 -OrderId "<uuid>" -Email "bhanu.test@example.com" -Reason "Testing cancellation functionality"

.NOTES
    - Never prints, logs, or writes passwords, Authorization headers, or JWT access tokens.
    - Does not modify source code, database schema, or environment files.
#>
[CmdletBinding()]
param(
    [string]$BaseUrl = "http://localhost:8080",
    [string]$OrderId = "b70f8b85-8e94-4e79-85c6-794aaefdd85b",
    [string]$Email = "bhanu.test@example.com",
    [string]$Reason = "Testing cancellation functionality",
    [string]$PostgresContainer = "tomato-live-postgres",
    [string]$PostgresUser = "tomato_user",
    [string]$PostgresDb = "tomato_live"
)

$ErrorActionPreference = "Stop"

# --- Input validation (also prevents SQL/URL injection) ---
$parsedOrderGuid = [guid]::Empty
if (-not [guid]::TryParse($OrderId, [ref]$parsedOrderGuid)) {
    throw "Invalid OrderId '$OrderId'. Must be a valid UUID."
}
$OrderId = $parsedOrderGuid.ToString()

if ([string]::IsNullOrWhiteSpace($Email)) {
    throw "Email must not be empty."
}
$Email = $Email.Trim()

if ($Reason.Length -gt 500) {
    throw "Reason must not exceed 500 characters."
}

$safePgIdentPattern = '^[a-zA-Z0-9_.-]+$'
if ($PostgresContainer -notmatch $safePgIdentPattern -or $PostgresUser -notmatch $safePgIdentPattern -or $PostgresDb -notmatch $safePgIdentPattern) {
    throw "Invalid PostgreSQL container, user, or database identifier."
}

$BaseUrl = $BaseUrl.TrimEnd("/")

function Convert-SecureStringToPlainText {
    param([Parameter(Mandatory = $true)][Security.SecureString]$SecureValue)
    $bstr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($SecureValue)
    try {
        return [Runtime.InteropServices.Marshal]::PtrToStringAuto($bstr)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($bstr)
    }
}

function Invoke-SafeHttpRequest {
    param(
        [Parameter(Mandatory = $true)][string]$Method,
        [Parameter(Mandatory = $true)][string]$Uri,
        [hashtable]$Headers = @{},
        [AllowNull()][string]$JsonBody = $null
    )

    $params = @{
        Method          = $Method
        Uri             = $Uri
        Headers         = $Headers
        UseBasicParsing = $true
        TimeoutSec      = 15
    }
    $methodUpper = $Method.ToUpperInvariant()
    if ($methodUpper -in @("POST", "PUT", "PATCH") -and $PSBoundParameters.ContainsKey("JsonBody") -and -not [string]::IsNullOrEmpty($JsonBody)) {
        $params.ContentType = "application/json; charset=utf-8"
        $params.Body = $JsonBody
    }

    try {
        $resp = Invoke-WebRequest @params
        $parsed = $null
        if (-not [string]::IsNullOrWhiteSpace($resp.Content)) {
            try { $parsed = $resp.Content | ConvertFrom-Json } catch { $parsed = $null }
        }
        return [pscustomobject]@{
            StatusCode = [int]$resp.StatusCode
            Json       = $parsed
        }
    } catch {
        $webResp = $_.Exception.Response
        if ($null -eq $webResp) {
            throw "HTTP request failed ($Method $Uri): $($_.Exception.Message)"
        }
        $statusCode = [int]$webResp.StatusCode
        $errBody = ""
        $stream = $webResp.GetResponseStream()
        if ($null -ne $stream) {
            $reader = New-Object System.IO.StreamReader($stream)
            try {
                $errBody = $reader.ReadToEnd()
            } finally {
                $reader.Dispose()
            }
        }
        $parsedErr = $null
        if (-not [string]::IsNullOrWhiteSpace($errBody)) {
            try { $parsedErr = $errBody | ConvertFrom-Json } catch { $parsedErr = $null }
        }
        return [pscustomobject]@{
            StatusCode = $statusCode
            Json       = $parsedErr
        }
    }
}

function Invoke-ReadOnlyPsqlSingleRow {
    param([Parameter(Mandatory = $true)][string]$Sql)
    $output = & docker exec -i $PostgresContainer psql -U $PostgresUser -d $PostgresDb -v ON_ERROR_STOP=1 -t -A -F "|" -c $Sql
    if ($LASTEXITCODE -ne 0) {
        throw "Read-only PostgreSQL query failed with exit code $LASTEXITCODE."
    }
    $lines = @($output | Where-Object { -not [string]::IsNullOrWhiteSpace($_) })
    if ($lines.Count -ne 1) {
        throw "Expected exactly 1 row from PostgreSQL query, got $($lines.Count)."
    }
    return $lines[0].Trim()
}

function Write-SafeCancelSummary {
    param(
        [Parameter(Mandatory = $true)][string]$Label,
        [Parameter(Mandatory = $true)][int]$StatusCode,
        [object]$Json
    )
    Write-Host ""
    Write-Host "=== $Label (HTTP $StatusCode) ==="
    if ($null -eq $Json) {
        Write-Host "No JSON response body returned."
        return
    }
    [pscustomobject]@{
        orderId           = $Json.orderId
        status            = $Json.status
        paymentStatus     = $Json.paymentStatus
        assignedRiderId   = $Json.assignedRiderId
        alreadyCancelled  = $Json.alreadyCancelled
        expiredOfferCount = $Json.expiredOfferCount
        capacityReleased  = $Json.capacityReleased
        refundRequired    = $Json.refundRequired
        message           = $Json.message
        cancelledAt       = $Json.cancelledAt
    } | Format-List
}

function Write-SafeErrorSummary {
    param(
        [Parameter(Mandatory = $true)][string]$Label,
        [Parameter(Mandatory = $true)][int]$StatusCode,
        [object]$Json
    )
    $msg = if ($null -ne $Json -and $null -ne $Json.message) { [string]$Json.message } else { "(no error message)" }
    $err = if ($null -ne $Json -and $null -ne $Json.error) { [string]$Json.error } else { "" }
    Write-Host "$Label failed with HTTP $StatusCode $err : $msg"
}

$securePassword = $null
$plainPassword = $null
$loginBody = $null
$loginResp = $null
$accessToken = $null
$authenticatedUserId = $null
$authenticatedRole = $null
$authHeaders = $null

try {
    # 1. Prompt securely for customer password and authenticate
    $securePassword = Read-Host -Prompt "Enter password for $Email" -AsSecureString
    if ($null -eq $securePassword -or $securePassword.Length -eq 0) {
        throw "Password cannot be empty."
    }

    $plainPassword = Convert-SecureStringToPlainText -SecureValue $securePassword
    $loginBody = @{
        email    = $Email
        password = $plainPassword
    } | ConvertTo-Json -Compress

    # Immediately discard plaintext password reference after building JSON payload
    $plainPassword = $null
    $securePassword.Dispose()
    $securePassword = $null

    Write-Host "Authenticating as $Email..."
    $loginResp = Invoke-SafeHttpRequest -Method "POST" -Uri "$BaseUrl/api/auth/login" -JsonBody $loginBody
    $loginBody = $null

    if ($loginResp.StatusCode -ne 200 -or $null -eq $loginResp.Json -or [string]::IsNullOrWhiteSpace($loginResp.Json.accessToken)) {
        Write-SafeErrorSummary -Label "Login" -StatusCode $loginResp.StatusCode -Json $loginResp.Json
        throw "Authentication failed. Aborting without calling cancellation."
    }

    $accessToken = [string]$loginResp.Json.accessToken
    $authenticatedUserId = [string]$loginResp.Json.userId
    $authenticatedRole = [string]$loginResp.Json.role
    $loginResp = $null

    if ($authenticatedRole -ne "CUSTOMER") {
        throw "Expected authenticated role CUSTOMER, got '$authenticatedRole'. Aborting safely."
    }

    $authHeaders = @{ Authorization = "Bearer $accessToken" }
    $accessToken = $null

    Write-Host "Authenticated: userId=$authenticatedUserId role=$authenticatedRole"

    # 2. Verify ownership and initial status via GET /api/orders/{id}
    $orderResp = Invoke-SafeHttpRequest -Method "GET" -Uri "$BaseUrl/api/orders/$OrderId" -Headers $authHeaders
    if ($orderResp.StatusCode -ne 200 -or $null -eq $orderResp.Json) {
        Write-SafeErrorSummary -Label "GET /api/orders/$OrderId" -StatusCode $orderResp.StatusCode -Json $orderResp.Json
        throw "Could not verify target order before cancellation. Aborting."
    }

    if ([string]$orderResp.Json.customerId -ne $authenticatedUserId) {
        throw "Ownership mismatch: order customerId '$($orderResp.Json.customerId)' does not match authenticated userId '$authenticatedUserId'. Aborting."
    }
    if ([string]$orderResp.Json.status -ne "PLACED") {
        throw "Precondition failed: API reports order status '$($orderResp.Json.status)' (expected 'PLACED'). Aborting."
    }

    Write-Host "API pre-check passed: orderId=$OrderId customerId=$($orderResp.Json.customerId) status=$($orderResp.Json.status)"

    # 3. Verify payment_status=PENDING and capture read-only DB baseline BEFORE cancelling
    $preOrderRow = Invoke-ReadOnlyPsqlSingleRow -Sql "SELECT customer_id, status, payment_status, COALESCE(assigned_rider_id::text, '') FROM orders WHERE id = '$OrderId';"
    $preParts = $preOrderRow -split '\|'
    $dbCustomerId = $preParts[0]
    $dbStatus = $preParts[1]
    $dbPaymentStatus = $preParts[2]
    $dbAssignedRiderId = $preParts[3]

    if ($dbCustomerId -ne $authenticatedUserId) {
        throw "DB ownership mismatch: orders.customer_id '$dbCustomerId' != '$authenticatedUserId'. Aborting."
    }
    if ($dbStatus -ne "PLACED") {
        throw "DB precondition failed: orders.status is '$dbStatus' (expected 'PLACED'). Aborting."
    }
    if ($dbPaymentStatus -ne "PENDING") {
        throw "DB precondition failed: orders.payment_status is '$dbPaymentStatus' (expected 'PENDING'). Aborting."
    }

    $preBaselineRow = Invoke-ReadOnlyPsqlSingleRow -Sql "SELECT (SELECT count(*) FROM orders), (SELECT count(*) FROM orders WHERE status = 'PLACED'), (SELECT count(*) FROM orders WHERE status = 'CANCELLED'), (SELECT count(*) FROM rider_offers WHERE order_id = '$OrderId'), (SELECT count(*) FROM rider_offers), (SELECT COALESCE(sum(active_order_count), 0) FROM rider_dispatch_profiles);"
    $preBase = $preBaselineRow -split '\|'
    $preTotalOrders = [int]$preBase[0]
    $prePlacedOrders = [int]$preBase[1]
    $preCancelledOrders = [int]$preBase[2]
    $preOrderOffers = [int]$preBase[3]
    $preTotalOffers = [int]$preBase[4]
    $preActiveRiderLoad = [int]$preBase[5]

    $preOtherOrdersSql = "SELECT COALESCE(md5(string_agg(id::text || ':' || status || ':' || payment_status || ':' || COALESCE(assigned_rider_id::text, '') || ':' || version::text, ',' ORDER BY id)), 'empty') FROM orders WHERE id <> '$OrderId';"
    $preOtherOrdersHash = Invoke-ReadOnlyPsqlSingleRow -Sql $preOtherOrdersSql

    Write-Host "DB pre-check passed: status=$dbStatus payment_status=$dbPaymentStatus assigned_rider_id='$dbAssignedRiderId' offers_for_order=$preOrderOffers active_rider_load=$preActiveRiderLoad"

    # 4. Call cancellation endpoint (1st call)
    $cancelUrl = "$BaseUrl/api/orders/$OrderId/cancel"
    $cancelBody = @{ reason = $Reason } | ConvertTo-Json -Compress

    $firstResp = Invoke-SafeHttpRequest -Method "POST" -Uri $cancelUrl -Headers $authHeaders -JsonBody $cancelBody
    if ($firstResp.StatusCode -ne 200) {
        Write-SafeErrorSummary -Label "First cancellation call" -StatusCode $firstResp.StatusCode -Json $firstResp.Json
        throw "First cancellation call failed (expected HTTP 200)."
    }
    Write-SafeCancelSummary -Label "First cancellation call" -StatusCode $firstResp.StatusCode -Json $firstResp.Json

    if ($firstResp.Json.orderId -ne $OrderId) {
        throw "First call returned unexpected orderId '$($firstResp.Json.orderId)'."
    }
    if ($firstResp.Json.status -ne "CANCELLED") {
        throw "First call expected status='CANCELLED', got '$($firstResp.Json.status)'."
    }
    if ($firstResp.Json.paymentStatus -ne "PENDING") {
        throw "First call expected paymentStatus='PENDING', got '$($firstResp.Json.paymentStatus)'."
    }
    if ($firstResp.Json.alreadyCancelled -ne $false) {
        throw "First call expected alreadyCancelled=false, got '$($firstResp.Json.alreadyCancelled)'."
    }

    # 5. Call cancellation endpoint again (2nd call — idempotency verification)
    $secondResp = Invoke-SafeHttpRequest -Method "POST" -Uri $cancelUrl -Headers $authHeaders -JsonBody $cancelBody
    if ($secondResp.StatusCode -ne 200) {
        Write-SafeErrorSummary -Label "Second cancellation call" -StatusCode $secondResp.StatusCode -Json $secondResp.Json
        throw "Second cancellation call failed (expected HTTP 200)."
    }
    Write-SafeCancelSummary -Label "Second cancellation call (idempotency check)" -StatusCode $secondResp.StatusCode -Json $secondResp.Json

    if ($secondResp.Json.orderId -ne $OrderId) {
        throw "Second call returned unexpected orderId '$($secondResp.Json.orderId)'."
    }
    if ($secondResp.Json.status -ne "CANCELLED") {
        throw "Second call expected status='CANCELLED', got '$($secondResp.Json.status)'."
    }
    if ($secondResp.Json.paymentStatus -ne "PENDING") {
        throw "Second call expected paymentStatus='PENDING', got '$($secondResp.Json.paymentStatus)'."
    }
    if ($secondResp.Json.alreadyCancelled -ne $true) {
        throw "Second call expected alreadyCancelled=true, got '$($secondResp.Json.alreadyCancelled)'."
    }
    if ([int]$secondResp.Json.expiredOfferCount -ne 0) {
        throw "Second call expected expiredOfferCount=0, got '$($secondResp.Json.expiredOfferCount)'."
    }
    if ($secondResp.Json.capacityReleased -ne $false) {
        throw "Second call expected capacityReleased=false, got '$($secondResp.Json.capacityReleased)'."
    }

    # Clear auth header immediately after API calls complete
    $authHeaders = $null

    # 6. Read-only PostgreSQL post-verification
    $postOrderRow = Invoke-ReadOnlyPsqlSingleRow -Sql "SELECT status, payment_status, COALESCE(assigned_rider_id::text, ''), updated_at FROM orders WHERE id = '$OrderId';"
    $postParts = $postOrderRow -split '\|'
    $postStatus = $postParts[0]
    $postPaymentStatus = $postParts[1]
    $postAssignedRiderId = $postParts[2]
    $postUpdatedAt = $postParts[3]

    $postBaselineRow = Invoke-ReadOnlyPsqlSingleRow -Sql "SELECT (SELECT count(*) FROM orders), (SELECT count(*) FROM orders WHERE status = 'PLACED'), (SELECT count(*) FROM orders WHERE status = 'CANCELLED'), (SELECT count(*) FROM rider_offers WHERE order_id = '$OrderId'), (SELECT count(*) FROM rider_offers), (SELECT COALESCE(sum(active_order_count), 0) FROM rider_dispatch_profiles);"
    $postBase = $postBaselineRow -split '\|'
    $postTotalOrders = [int]$postBase[0]
    $postPlacedOrders = [int]$postBase[1]
    $postCancelledOrders = [int]$postBase[2]
    $postOrderOffers = [int]$postBase[3]
    $postTotalOffers = [int]$postBase[4]
    $postActiveRiderLoad = [int]$postBase[5]

    $postOtherOrdersHash = Invoke-ReadOnlyPsqlSingleRow -Sql $preOtherOrdersSql

    Write-Host ""
    Write-Host "=== Read-Only PostgreSQL Post-Verification ==="
    [pscustomobject]@{
        orderId              = $OrderId
        status               = $postStatus
        payment_status       = $postPaymentStatus
        assigned_rider_id    = $postAssignedRiderId
        updated_at           = $postUpdatedAt
        total_orders         = "$preTotalOrders -> $postTotalOrders"
        placed_orders        = "$prePlacedOrders -> $postPlacedOrders"
        cancelled_orders     = "$preCancelledOrders -> $postCancelledOrders"
        offers_for_order     = "$preOrderOffers -> $postOrderOffers"
        total_offers         = "$preTotalOffers -> $postTotalOffers"
        active_rider_load    = "$preActiveRiderLoad -> $postActiveRiderLoad"
        other_orders_changed = ($preOtherOrdersHash -ne $postOtherOrdersHash)
    } | Format-List

    if ($postStatus -ne "CANCELLED") {
        throw "DB post-check failed: expected orders.status='CANCELLED', got '$postStatus'."
    }
    if ($postPaymentStatus -ne "PENDING") {
        throw "DB post-check failed: expected orders.payment_status='PENDING', got '$postPaymentStatus'."
    }
    if ($postTotalOrders -ne $preTotalOrders) {
        throw "DB post-check failed: total orders changed ($preTotalOrders -> $postTotalOrders)."
    }
    if ($postPlacedOrders -ne ($prePlacedOrders - 1)) {
        throw "DB post-check failed: PLACED count did not decrement by exactly 1 ($prePlacedOrders -> $postPlacedOrders)."
    }
    if ($postCancelledOrders -ne ($preCancelledOrders + 1)) {
        throw "DB post-check failed: CANCELLED count did not increment by exactly 1 ($preCancelledOrders -> $postCancelledOrders)."
    }
    if ($postOrderOffers -ne $preOrderOffers -or $postTotalOffers -ne $preTotalOffers) {
        throw "DB post-check failed: rider_offers row counts changed unexpectedly."
    }
    if ($postActiveRiderLoad -ne $preActiveRiderLoad) {
        throw "DB post-check failed: rider active_order_count sum changed ($preActiveRiderLoad -> $postActiveRiderLoad)."
    }
    if ($preOtherOrdersHash -ne $postOtherOrdersHash) {
        throw "DB post-check failed: unrelated orders were modified."
    }

    Write-Host "PASS: Order cancellation, idempotency, and PostgreSQL state verified cleanly."
} finally {
    if ($null -ne $securePassword) {
        $securePassword.Dispose()
    }
    $securePassword = $null
    $plainPassword = $null
    $loginBody = $null
    $loginResp = $null
    $accessToken = $null
    $authHeaders = $null
}
