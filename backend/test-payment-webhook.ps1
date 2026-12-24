<#
.SYNOPSIS
    Safely sends a signed payment.succeeded webhook request to the local Tomato Live backend.

.DESCRIPTION
    Reads PAYMENT_WEBHOOK_SECRET from the repository root .env file, builds an exact raw JSON
    payload, signs UTF-8 bytes of "<unix_timestamp>.<raw_json_body>" with HMAC-SHA256, and
    sends POST http://localhost:8080/api/payments/webhook with X-Signature.

    Never prints or logs PAYMENT_WEBHOOK_SECRET or the computed signature.
    Compatible with Windows PowerShell 5.1.

.PARAMETER OrderId
    UUID of an existing PLACED order.

.PARAMETER Amount
    Exact order total amount to include in the payment.succeeded webhook payload (e.g. 298.85).

.PARAMETER EventId
    Optional webhook event ID to reuse (for example, to test duplicate webhook idempotency).
    When omitted, a unique event ID is generated automatically.

.EXAMPLE
    .\backend\test-payment-webhook.ps1 -OrderId "550e8400-e29b-41d4-a716-446655440000" -Amount 298.85

.EXAMPLE
    .\backend\test-payment-webhook.ps1 -OrderId "550e8400-e29b-41d4-a716-446655440000" -Amount 298.85 -EventId "evt_duplicate_test_1"

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File .\backend\test-payment-webhook.ps1 -OrderId "550e8400-e29b-41d4-a716-446655440000" -Amount 298.85
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0, HelpMessage = "Order UUID to mark paid and accepted.")]
    [string]$OrderId,

    [Parameter(Mandatory = $true, Position = 1, HelpMessage = "Exact order total amount (e.g. 298.85).")]
    [decimal]$Amount,

    [Parameter(Mandatory = $false, Position = 2, HelpMessage = "Optional event ID for duplicate/idempotency testing.")]
    [string]$EventId
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

# Validate OrderId parameter as a UUID.
$parsedOrderId = [guid]::Empty
if ([string]::IsNullOrWhiteSpace($OrderId) -or -not [guid]::TryParse($OrderId.Trim(), [ref]$parsedOrderId)) {
    Write-Error "Invalid OrderId. Please provide a valid order UUID."
    exit 1
}
$normalizedOrderId = $parsedOrderId.ToString()

# Validate Amount is positive and format with invariant culture for valid JSON.
if ($Amount -le 0) {
    Write-Error "Invalid Amount. Please provide a positive amount greater than zero."
    exit 1
}
$amountJson = $Amount.ToString([System.Globalization.CultureInfo]::InvariantCulture)

# Locate and read PAYMENT_WEBHOOK_SECRET from root .env without printing it.
$envPath = Join-Path (Split-Path -Parent $PSScriptRoot) ".env"
if (-not (Test-Path -LiteralPath $envPath -PathType Leaf)) {
    Write-Error "Root .env file not found at: $envPath"
    exit 1
}

$webhookSecret = $null
foreach ($line in Get-Content -LiteralPath $envPath -Encoding UTF8) {
    $trimmed = $line.Trim()
    if ([string]::IsNullOrEmpty($trimmed) -or $trimmed.StartsWith("#")) {
        continue
    }
    if ($trimmed -match '^\s*PAYMENT_WEBHOOK_SECRET\s*=\s*(.*)\s*$') {
        $rawValue = $Matches[1].Trim()
        # Strip matching single or double surrounding quotes if present.
        if (($rawValue.Length -ge 2) -and (
            ($rawValue.StartsWith('"') -and $rawValue.EndsWith('"')) -or
            ($rawValue.StartsWith("'") -and $rawValue.EndsWith("'"))
        )) {
            $rawValue = $rawValue.Substring(1, $rawValue.Length - 2)
        }
        $webhookSecret = $rawValue
        break
    }
}

if ([string]::IsNullOrWhiteSpace($webhookSecret)) {
    Write-Error "PAYMENT_WEBHOOK_SECRET is missing or empty in root .env."
    exit 1
}

# Use caller-supplied EventId when provided, otherwise generate a unique event ID.
if (-not [string]::IsNullOrWhiteSpace($EventId)) {
    $resolvedEventId = $EventId.Trim()
} else {
    $resolvedEventId = "evt_" + [guid]::NewGuid().ToString("N")
}
$timestamp = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
$rawBody = '{"id":"' + $resolvedEventId + '","type":"payment.succeeded","data":{"order_id":"' + $normalizedOrderId + '","amount":' + $amountJson + '}}'

# Compute HMAC-SHA256 over exact UTF-8 bytes of "<timestamp>.<raw_json_body>".
$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$secretBytes = $utf8NoBom.GetBytes($webhookSecret)
$signedBytes = $utf8NoBom.GetBytes($timestamp.ToString() + "." + $rawBody)
$rawBodyBytes = $utf8NoBom.GetBytes($rawBody)

$hmac = New-Object System.Security.Cryptography.HMACSHA256
try {
    $hmac.Key = $secretBytes
    $hashBytes = $hmac.ComputeHash($signedBytes)
} finally {
    $hmac.Dispose()
}

$hexSignature = [System.BitConverter]::ToString($hashBytes).Replace("-", "").ToLowerInvariant()
$signatureHeader = "t=$timestamp,v1=$hexSignature"

# Clear sensitive variables once the header is constructed.
$webhookSecret = $null
$secretBytes = $null
$hexSignature = $null

$endpointUrl = "http://localhost:8080/api/payments/webhook"
$headers = @{
    "X-Signature" = $signatureHeader
}

Write-Host "Sending payment.succeeded webhook..."
Write-Host "Event ID : $resolvedEventId"
Write-Host "Order ID : $normalizedOrderId"
Write-Host "Amount   : $amountJson"
Write-Host "Endpoint : $endpointUrl"

try {
    $response = Invoke-WebRequest `
        -Uri $endpointUrl `
        -Method Post `
        -ContentType "application/json" `
        -Headers $headers `
        -Body $rawBodyBytes `
        -UseBasicParsing

    Write-Host "HTTP Status : $([int]$response.StatusCode) $($response.StatusDescription)"
    Write-Host "Response    : $($response.Content)"
} catch [System.Net.WebException] {
    $webResponse = $_.Exception.Response
    if ($null -ne $webResponse) {
        $statusCode = [int]$webResponse.StatusCode
        $statusDescription = $webResponse.StatusDescription
        $reader = New-Object System.IO.StreamReader($webResponse.GetResponseStream(), $utf8NoBom)
        try {
            $errorBody = $reader.ReadToEnd()
        } finally {
            $reader.Dispose()
            $webResponse.Dispose()
        }
        Write-Host "HTTP Status : $statusCode $statusDescription"
        Write-Host "Response    : $errorBody"
        exit 1
    } else {
        Write-Error "Request failed: $($_.Exception.Message)"
        exit 1
    }
} finally {
    $signatureHeader = $null
    $headers = $null
}
