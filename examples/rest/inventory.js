// A mock inventory and its supplier: the two remote services of the "Inventory and supplier over REST" example. Shared
// by the plain Node server (credit-service.js) and the Vercel functions (api/inventory/reserve.js, api/supplier/restock.js).
//
// Neither keeps anything between calls, so there is no real stock: each answer is random, and every run differs.
//   - reserve: about 7 orders in 10 find stock. An order the supplier has restocked brings its own units, so it is
//     always reserved, and no order goes round more than once.
//   - restock: about 6 requests in 10 are delivered, after a 300 ms lead time; the rest are unavailable.
//
// RPSO's rest adapter POSTs each call:
//   {"service": "RemoteInventoryService", "operation": "reserve", "sequenceId": "1000500", "version": "v001",
//    "inputs": {"token": {...}}}
// and publishes the answer, which has the shape a Java service returns:
//   {"inventoryResults": {..., "routing_decision": {"routing_path": "reserved"}}}

const { find, applicationNumber } = require('./credit');

const IN_STOCK = 0.7;
const DELIVERED = 0.6;
const LEAD_TIME_MS = 300;

/** Reserves one unit for the order. Routes "reserved" or "out_of_stock". */
function reserve(call, servedBy, random = Math.random) {
  const delivered = Number(find(call.inputs && call.inputs.token, 'delivered_units')) || 0;
  const reserved = delivered > 0 || random() < IN_STOCK;
  return {
    inventoryResults: {
      order_id: 'ORDER-' + applicationNumber(call.sequenceId),
      delivered_units: delivered,
      order_status: reserved ? 'reserved' : 'backordered',
      served_by: servedBy,
      routing_decision: { routing_path: reserved ? 'reserved' : 'out_of_stock' }
    }
  };
}

/** Restocks a backordered order. The result is the order itself, sent back to the inventory as its token. Routes
 *  "restocked" or "unavailable". */
function restock(call, servedBy, random = Math.random) {
  const delivers = random() < DELIVERED;
  return {
    token: {
      order_id: 'ORDER-' + applicationNumber(call.sequenceId),
      delivered_units: delivers ? 1 : 0,
      supplier_status: delivers ? 'delivered' : 'unavailable',
      served_by: servedBy,
      routing_decision: { routing_path: delivers ? 'restocked' : 'unavailable' }
    }
  };
}

/** How long an answer takes to prepare: the supplier's lead time when it delivers. */
function delayMs(answer) {
  return answer.token && answer.token.delivered_units > 0 ? LEAD_TIME_MS : 0;
}

module.exports = { reserve, restock, delayMs };
