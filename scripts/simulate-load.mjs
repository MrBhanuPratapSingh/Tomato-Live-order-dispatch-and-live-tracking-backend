#!/usr/bin/env node
/**
 * Tomato Live — G2 Load & Concurrency Simulator
 *
 * Seeds 100 moving riders, 5 restaurants, and 20 customers via POST /api/eval/actors
 * (in batches of <= 50 per role to respect EvalActorsRequest.MAX_ACTORS_PER_ROLE),
 * creates 200 orders, confirms payments via HMAC-SHA256 webhooks, transitions orders
 * to READY, continuously moves riders every 5 seconds, accepts offers (including
 * concurrent duplicate accept probes), and reports assignment/capacity/latency metrics.
 *
 * Usage (against LOCAL environment only — never run against production):
 *   PAYMENT_WEBHOOK_SECRET=whsec_aiopen_r2_test node scripts/simulate-load.mjs
 *
 * Flags:
 *   --base-url <url>        Default: http://localhost:8080
 *   --riders <n>            Default: 100
 *   --orders <n>            Default: 200
 *   --restaurants <n>       Default: 5
 *   --customers <n>         Default: 20
 *   --rider-capacity <n>    Default: 3
 *   --concurrency <n>       Default: 20
 *   --center-lat <num>      Default: 28.6315
 *   --center-lng <num>      Default: 77.2167
 *   --wait-timeout-s <n>    Default: 120
 *   --allow-non-local       Required if base-url is not localhost / 127.0.0.1
 */

import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { performance } from 'node:perf_hooks';

function parseArgs(argv) {
  const args = {
    baseUrl: 'http://localhost:8080',
    riders: 100,
    orders: 200,
    restaurants: 5,
    customers: 20,
    riderCapacity: 3,
    concurrency: 20,
    centerLat: 28.6315,
    centerLng: 77.2167,
    waitTimeoutS: 120,
    allowNonLocal: false,
  };
  for (let i = 0; i < argv.length; i += 1) {
    const flag = argv[i];
    if (flag === '--allow-non-local') {
      args.allowNonLocal = true;
      continue;
    }
    const val = argv[i + 1];
    if (val === undefined) throw new Error(`Missing value for ${flag}`);
    i += 1;
    switch (flag) {
      case '--base-url': args.baseUrl = val.replace(/\/+$/, ''); break;
      case '--riders': args.riders = Number(val); break;
      case '--orders': args.orders = Number(val); break;
      case '--restaurants': args.restaurants = Number(val); break;
      case '--customers': args.customers = Number(val); break;
      case '--rider-capacity': args.riderCapacity = Number(val); break;
      case '--concurrency': args.concurrency = Number(val); break;
      case '--center-lat': args.centerLat = Number(val); break;
      case '--center-lng': args.centerLng = Number(val); break;
      case '--wait-timeout-s': args.waitTimeoutS = Number(val); break;
      default: throw new Error(`Unknown flag: ${flag}`);
    }
  }
  return args;
}

function loadWebhookSecret() {
  if (process.env.PAYMENT_WEBHOOK_SECRET && process.env.PAYMENT_WEBHOOK_SECRET.trim()) {
    return process.env.PAYMENT_WEBHOOK_SECRET.trim();
  }
  const envPath = path.resolve(process.cwd(), '.env');
  if (fs.existsSync(envPath)) {
    for (const line of fs.readFileSync(envPath, 'utf8').split(/\r?\n/)) {
      const match = line.match(/^\s*PAYMENT_WEBHOOK_SECRET\s*=\s*(.*)\s*$/);
      if (match && match[1].trim()) {
        return match[1].trim();
      }
    }
  }
  throw new Error('PAYMENT_WEBHOOK_SECRET is required (set env var or root .env).');
}

function isLocalUrl(rawUrl) {
  const host = new URL(rawUrl).hostname;
  return host === 'localhost' || host === '127.0.0.1' || host === '::1';
}

function signWebhook(secret, rawBody) {
  const ts = Math.floor(Date.now() / 1000);
  const sig = crypto.createHmac('sha256', secret).update(`${ts}.${rawBody}`, 'utf8').digest('hex');
  return `t=${ts},v1=${sig}`;
}

async function runPool(items, concurrency, fn) {
  let index = 0;
  const results = new Array(items.length);
  const workers = Array.from({ length: Math.min(concurrency, items.length) }, async () => {
    while (index < items.length) {
      const current = index++;
      results[current] = await fn(items[current], current);
    }
  });
  await Promise.all(workers);
  return results;
}

async function requestJson(url, options = {}) {
  const resp = await fetch(url, {
    ...options,
    signal: AbortSignal.timeout(15000),
  });
  const text = await resp.text();
  let json = null;
  if (text) {
    try { json = JSON.parse(text); } catch { json = null; }
  }
  return { status: resp.status, ok: resp.ok, text, json };
}

function percentile(sorted, p) {
  if (sorted.length === 0) return null;
  const idx = Math.min(sorted.length - 1, Math.max(0, Math.ceil((p / 100) * sorted.length) - 1));
  return Math.round(sorted[idx]);
}

async function seedActors(args) {
  const riders = [];
  const restaurants = [];
  const customers = [];
  let remR = args.riders;
  let remRest = args.restaurants;
  let remCust = args.customers;
  const MAX_PER_CALL = 50;

  while (remR > 0 || remRest > 0 || remCust > 0) {
    const batch = {
      riders: Math.min(MAX_PER_CALL, remR),
      restaurants: Math.min(MAX_PER_CALL, remRest),
      customers: Math.min(MAX_PER_CALL, remCust),
      near: { lat: args.centerLat, lng: args.centerLng },
      rider_capacity: args.riderCapacity,
    };
    const res = await requestJson(`${args.baseUrl}/api/eval/actors`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(batch),
    });
    if (!res.ok) {
      throw new Error(`POST /api/eval/actors failed (HTTP ${res.status}): ${res.text.slice(0, 200)}. Ensure EVAL_ENABLED=true on local backend.`);
    }
    riders.push(...(res.json.riders || []));
    restaurants.push(...(res.json.restaurants || []));
    customers.push(...(res.json.customers || []));
    remR -= batch.riders;
    remRest -= batch.restaurants;
    remCust -= batch.customers;
  }
  return { riders, restaurants, customers };
}

async function main() {
  const args = parseArgs(process.argv.slice(2));
  if (!isLocalUrl(args.baseUrl) && !args.allowNonLocal) {
    throw new Error(`Refusing to load-test non-local target (${args.baseUrl}). Pass --allow-non-local only for an isolated test environment.`);
  }
  if (args.baseUrl.includes('tomato-live-demo.duckdns.org')) {
    throw new Error('Safety guard: refusing to run load simulation against production domain.');
  }

  const webhookSecret = loadWebhookSecret();
  const startedAt = performance.now();
  const failed = { create: 0, payment: 0, ready: 0, location: 0, poll: 0, accept: 0 };
  const assignedByOrder = new Map();
  const activeCountByRider = new Map();
  const readyAtByOrder = new Map();
  let preExistingOrdersAssigned = 0;
  const dispatchLatencies = [];
  let duplicateAssignments = 0;
  let duplicateAcceptProbesSent = 0;
  let duplicateAcceptProbesRejected = 0;

  console.log(`=== Tomato Live G2 Simulation ===`);
  console.log(`Target: ${args.baseUrl} | riders=${args.riders} | orders=${args.orders} | capacity=${args.riderCapacity}`);

  const { riders, restaurants, customers } = await seedActors(args);
  console.log(`Seeded: riders=${riders.length}, restaurants=${restaurants.length}, customers=${customers.length}`);

  // Initialize moving rider coordinates clustered around center
  const riderState = riders.map((r, i) => {
    const angle = (2 * Math.PI * i) / Math.max(1, riders.length);
    const radiusDeg = 0.003 + (i % 5) * 0.0015;
    return {
      ...r,
      lat: args.centerLat + Math.sin(angle) * radiusDeg,
      lng: args.centerLng + Math.cos(angle) * radiusDeg,
      angle,
    };
  });

  // Periodic moving rider heartbeat every 5 seconds (with overlap guard)
  let stopMoving = false;
  let movingInFlight = false;
  const moveRiders = async () => {
    if (movingInFlight || stopMoving) return;
    movingInFlight = true;
    try {
      await runPool(riderState, Math.min(25, args.concurrency), async (r) => {
        if (stopMoving) return;
        r.angle += 0.08;
        r.lat = args.centerLat + Math.sin(r.angle) * 0.004;
        r.lng = args.centerLng + Math.cos(r.angle) * 0.004;
        try {
          const res = await requestJson(`${args.baseUrl}/api/riders/${r.id}/location`, {
            method: 'POST',
            headers: {
              'Content-Type': 'application/json',
              Authorization: `Bearer ${r.token}`,
            },
            body: JSON.stringify({ latitude: r.lat, longitude: r.lng }),
          });
          if (!res.ok) failed.location += 1;
        } catch {
          failed.location += 1;
        }
      });
    } finally {
      movingInFlight = false;
    }
  };
  await moveRiders();
  const moveTimer = setInterval(() => { void moveRiders(); }, 5000);

  // Create orders
  const orderSpecs = Array.from({ length: args.orders }, (_, i) => ({
    index: i,
    customer: customers[i % customers.length],
    restaurant: restaurants[i % restaurants.length],
    amount: 199 + (i % 5) * 50,
    idemKey: `g2-sim-${Date.now()}-${i}-${crypto.randomBytes(4).toString('hex')}`,
  }));

  const createdOrders = [];
  await runPool(orderSpecs, args.concurrency, async (spec) => {
    try {
      const res = await requestJson(`${args.baseUrl}/api/orders`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${spec.customer.token}`,
          'Idempotency-Key': spec.idemKey,
        },
        body: JSON.stringify({
          restaurantId: spec.restaurant.id,
          totalAmount: spec.amount,
          deliveryAddress: `G2 Sim Address #${spec.index}`,
          deliveryLatitude: args.centerLat + ((spec.index % 10) - 5) * 0.001,
          deliveryLongitude: args.centerLng + ((spec.index % 7) - 3) * 0.001,
        }),
      });
      if (!res.ok) {
        failed.create += 1;
        return;
      }
      const orderId = res.json?.id ?? res.json?.orderId;
      const total = res.json?.total ?? res.json?.totalAmount ?? spec.amount;
      if (!orderId) {
        failed.create += 1;
        return;
      }
      createdOrders.push({ id: orderId, total, restaurant: spec.restaurant, customer: spec.customer });
    } catch {
      failed.create += 1;
    }
  });
  console.log(`Orders created: ${createdOrders.length}/${args.orders} (failed=${failed.create})`);

  // Pay via signed webhook (PLACED -> ACCEPTED)
  const paidOrders = [];
  await runPool(createdOrders, args.concurrency, async (ord) => {
    const rawBody = JSON.stringify({
      id: `evt_g2_${ord.id}_${crypto.randomBytes(4).toString('hex')}`,
      type: 'payment.succeeded',
      data: { order_id: ord.id, amount: ord.total },
    });
    try {
      const res = await requestJson(`${args.baseUrl}/api/payments/webhook`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          'X-Signature': signWebhook(webhookSecret, rawBody),
        },
        body: rawBody,
      });
      if (res.ok) {
        paidOrders.push(ord);
      } else {
        failed.payment += 1;
      }
    } catch {
      failed.payment += 1;
    }
  });
  console.log(`Orders paid & accepted: ${paidOrders.length}/${createdOrders.length} (failed=${failed.payment})`);

  // Transition to READY (triggers async RabbitMQ dispatch)
  const readyOrders = [];
  await runPool(paidOrders, args.concurrency, async (ord) => {
    try {
      const res = await requestJson(`${args.baseUrl}/api/orders/${ord.id}/status`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${ord.restaurant.token}`,
        },
        body: JSON.stringify({ status: 'READY' }),
      });
      if (res.ok) {
        readyAtByOrder.set(ord.id, performance.now());
        readyOrders.push(ord);
      } else {
        failed.ready += 1;
      }
    } catch {
      failed.ready += 1;
    }
  });
  console.log(`Orders READY: ${readyOrders.length}/${paidOrders.length} (failed=${failed.ready})`);

  // Poll rider offers and accept until all READY orders assigned or timeout
  const deadline = performance.now() + args.waitTimeoutS * 1000;
  let dupSampleRemaining = 10;

  while (assignedByOrder.size < readyOrders.length && performance.now() < deadline) {
    await runPool(riderState, Math.min(25, args.concurrency), async (r) => {
      if ((activeCountByRider.get(r.id) || 0) >= args.riderCapacity) return;
      try {
        const res = await requestJson(`${args.baseUrl}/api/riders/${r.id}/offers`, {
          method: 'GET',
          headers: { Authorization: `Bearer ${r.token}` },
        });
        if (!res.ok) {
          failed.poll += 1;
          return;
        }
        const offers = res.json?.offers || [];
        for (const offer of offers) {
          const offerId = offer.offer_id;
          const orderId = offer.order_id;
          if (!offerId || !orderId) continue;

          const doAccept = () => requestJson(`${args.baseUrl}/api/riders/${r.id}/offers/${offerId}/accept`, {
            method: 'POST',
            headers: { Authorization: `Bearer ${r.token}` },
          });

          if (dupSampleRemaining > 0) {
            dupSampleRemaining -= 1;
            duplicateAcceptProbesSent += 1;
            const [a1, a2] = await Promise.all([doAccept(), doAccept()]);
            const okCount = (a1.ok ? 1 : 0) + (a2.ok ? 1 : 0);
            if (okCount === 1) duplicateAcceptProbesRejected += 1;
            if (okCount > 1) duplicateAssignments += 1;
            if (okCount >= 1) {
              activeCountByRider.set(r.id, (activeCountByRider.get(r.id) || 0) + 1);
              if (readyAtByOrder.has(orderId)) {
                const prev = assignedByOrder.get(orderId);
                if (prev && prev !== r.id) duplicateAssignments += 1;
                if (!prev) {
                  assignedByOrder.set(orderId, r.id);
                  dispatchLatencies.push(performance.now() - readyAtByOrder.get(orderId));
                }
              } else {
                preExistingOrdersAssigned += 1;
              }
            }
          } else {
            const acc = await doAccept();
            if (acc.ok) {
              activeCountByRider.set(r.id, (activeCountByRider.get(r.id) || 0) + 1);
              if (readyAtByOrder.has(orderId)) {
                const prev = assignedByOrder.get(orderId);
                if (prev && prev !== r.id) duplicateAssignments += 1;
                if (!prev) {
                  assignedByOrder.set(orderId, r.id);
                  dispatchLatencies.push(performance.now() - readyAtByOrder.get(orderId));
                }
              } else {
                preExistingOrdersAssigned += 1;
              }
            } else if (acc.status !== 409) {
              failed.accept += 1;
            }
          }
        }
      } catch {
        failed.poll += 1;
      }
    });
    if (assignedByOrder.size < readyOrders.length) {
      await new Promise((resolve) => setTimeout(resolve, 750));
    }
  }

  stopMoving = true;
  clearInterval(moveTimer);

  let capacityViolations = 0;
  let maxActiveOrdersPerRider = 0;
  for (const count of activeCountByRider.values()) {
    if (count > maxActiveOrdersPerRider) maxActiveOrdersPerRider = count;
    if (count > args.riderCapacity) capacityViolations += 1;
  }

  const sortedLat = [...dispatchLatencies].sort((a, b) => a - b);
  const avgLat = sortedLat.length
    ? Math.round(sortedLat.reduce((sum, v) => sum + v, 0) / sortedLat.length)
    : null;
  const totalFailed = Object.values(failed).reduce((s, v) => s + v, 0);
  const durationSeconds = Number(((performance.now() - startedAt) / 1000).toFixed(2));

  const summary = {
    target: args.baseUrl,
    ridersSeeded: riders.length,
    riderCapacity: args.riderCapacity,
    ordersRequested: args.orders,
    ordersCreated: createdOrders.length,
    ordersPaidAccepted: paidOrders.length,
    ordersReady: readyOrders.length,
    ordersAssigned: assignedByOrder.size,
    ordersUnassigned: readyOrders.length - assignedByOrder.size,
    preExistingOrdersAssigned,
    duplicateAssignments,
    capacityViolations,
    maxActiveOrdersPerRider,
    duplicateAcceptProbes: {
      sent: duplicateAcceptProbesSent,
      cleanlyRejected: duplicateAcceptProbesRejected,
    },
    dispatchLatencyMs: {
      min: sortedLat.length ? Math.round(sortedLat[0]) : null,
      p50: percentile(sortedLat, 50),
      p95: percentile(sortedLat, 95),
      max: sortedLat.length ? Math.round(sortedLat[sortedLat.length - 1]) : null,
      avg: avgLat,
    },
    failedRequests: { total: totalFailed, byStage: failed },
    durationSeconds,
  };

  console.log('\n=== G2 Simulation Report ===');
  console.log(JSON.stringify(summary, null, 2));

  if (duplicateAssignments > 0 || capacityViolations > 0) {
    process.exitCode = 1;
  }
}

main().catch((err) => {
  console.error(`Simulation failed: ${err.message}`);
  process.exit(1);
});
