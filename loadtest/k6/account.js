// Account scenario: every VU acts as its own Customer and reads its Account.
import http from 'k6/http';
import { check, fail } from 'k6';
import { LOAD, MAX_VUS, RATE, arrivalRate, handleSummary, summaryOptions } from './lib/summary.js';
import { savedTokens } from './lib/customers.js';

export { handleSummary };

const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';
const ME_URL = `${BASE_URL}/api/me`;
const STATUS_CHECK = { 'status is 200': (r) => r.status === 200 };
// Cap preAllocatedVUs so sub-millisecond reads reuse keep-alive connections instead of bursting 1,600+ cold TCP SYN handshakes at t=0.
const MAX_PREALLOCATED_VUS = 256;
const tokens = savedTokens();
const maxVUs = Math.min(tokens.length, MAX_VUS);
const accountArrival = arrivalRate(maxVUs, MAX_PREALLOCATED_VUS);
let vuParams;

export const options = {
	...summaryOptions,
	scenarios: { account: accountArrival },
};

export function setup() {
	// Pre-warm JWT verification cache and PostgreSQL shared buffers up to RATE before the measured step.
	const warmCount = Math.min(maxVUs, Math.max(accountArrival.preAllocatedVUs, RATE));
	const batchSize = 200;
	for (let i = 0; i < warmCount; i += batchSize) {
		const requests = tokens.slice(i, Math.min(i + batchSize, warmCount)).map((token) => [
			'GET',
			ME_URL,
			null,
			{ responseType: 'none', headers: { Authorization: `Bearer ${token}` } },
		]);
		const responses = http.batch(requests);
		for (let j = 0; j < responses.length; j += 1) {
			if (responses[j].status !== 200) {
				fail(`setup warmup token ${i + j}: HTTP ${responses[j].status}`);
			}
		}
	}
}

export default function () {
	if (!vuParams) {
		const token = tokens[__VU - 1];
		if (!token) fail(`VU ${__VU} has no Customer`);
		vuParams = {
			...LOAD,
			responseType: 'none',
			headers: { Authorization: `Bearer ${token}` },
		};
	}
	const res = http.get(ME_URL, vuParams);
	check(res, STATUS_CHECK);
}
