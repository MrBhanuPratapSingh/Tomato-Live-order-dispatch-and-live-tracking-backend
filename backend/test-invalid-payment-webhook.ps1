<#
.SYNOPSIS
    Sends a payment.succeeded webhook with a deliberately invalid X-Signature header.

.DESCRIPTION
    Verifies that POST http://localhost:8080/api/payments/webhook rejects invalid HMAC
    signatures (expected HTTP 401 Unauthorized) without reading or printing
    PAYMENT_WEBHOOK_SECRET or accessing .env.

    Compatible with Windows PowerShell 5.1.

.PARAMETER OrderId
    UUID of an existing order to include in the test payload.

.EXAMPLE
    .\backend\test-invalid-payment-webhook.ps1 -OrderId "550e8400-e29b-41d4-a716-446655440000"

.EXAMPLE
    powershell -ExecutionPolicy Bypass -File .\backend\test-invalid-payment-webhook.ps1 -OrderId "550e8400-e29b-41d4-a716-446655440000"
#>
[CmdletBinding()]
param(
    [Parameter(Mandatory = $true, Position = 0, HelpMessage = "Order UUID to include in the payload.")]
    [string]$OrderId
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

$eventId = "evt_" + [guid]::NewGuid().ToString("N")
$timestamp = [DateTimeOffset]::UtcNow.ToUnixTimeSeconds()
$rawBody = '{"id":"' + $eventId + '","type":"payment.succeeded","data":{"order_id":"' + $normalizedOrderId + '","amount":299}}'

$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$rawBodyBytes = $utf8NoBom.GetBytes($rawBody)

# Deliberately invalid 64-char hex HMAC-SHA256 signature.
$invalidHexSignature = "0" * 64
$endpointUrl = "http://localhost:8080/api/payments/webhook"
$headers = @{
    "X-Signature" = "t=$timestamp,v1=$invalidHexSignature"
}

Write-Host "Sending payment.succeeded webhook with invalid signature..."
Write-Host "Event ID : $eventId"
Write-Host "Order ID : $normalizedOrderId"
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
    } else {
        Write-Error "Request failed: $($_.Exception.Message)"
        exit 1
    }
}
