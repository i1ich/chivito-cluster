// Friday night: 500 orders per minute for 5 minutes.
//   k6 run load/friday-rush.js
//
// k6 may not resolve *.localhost (it fails on Windows), so it connects to
// 127.0.0.1 and sends the Host header the Gateway routes on.
//
// constant-arrival-rate keeps the arrival rate fixed even when the truck gets
// slow, which is what real hungry customers do. (A fixed number of VUs would
// politely slow down with the server and hide the problem.)
import http from 'k6/http';
import { check } from 'k6';

const BASE_URL = __ENV.BASE_URL || 'http://127.0.0.1:8080';
const HOST = __ENV.HOST_HEADER || 'chivito.localhost';
const MENU = ['chivito-al-plato', 'chivito-canadiense', 'chivito-vegano'];

export const options = {
  scenarios: {
    friday_rush: {
      executor: 'constant-arrival-rate',
      rate: 500,
      timeUnit: '1m',
      duration: '5m',
      preAllocatedVUs: 20,
      maxVUs: 100,
    },
  },
  thresholds: {
    // Taking an order must stay fast and reliable, even while cooks are scaling.
    http_req_failed: ['rate<0.01'],
    http_req_duration: ['p(95)<500'],
  },
};

export default function () {
  const item = MENU[Math.floor(Math.random() * MENU.length)];
  const res = http.post(
    `${BASE_URL}/orders`,
    JSON.stringify({ item, quantity: 1 }),
    { headers: { 'Content-Type': 'application/json', Host: HOST } },
  );
  check(res, { 'order accepted (201)': (r) => r.status === 201 });
}
