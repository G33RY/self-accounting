import { setupNetwork } from "@msw/cloudflare";
import { http, HttpResponse } from "msw";

export const network = setupNetwork();
// Any outbound request without a handler fails the test, so nothing reaches the real network.
network.configure({ onUnhandledFrame: "error" });

export const TEST_APP_URL = "https://app.test";
export const TEST_BOT_TOKEN = "test-bot-token";

export interface RecordedRequest {
	headers: Headers;
	body: string;
}

/** Records Telegram messages; returns their texts in order. */
export function recordTelegram(options: { failing?: boolean } = {}): Array<string> {
	const texts: Array<string> = [];
	network.use(
		http.post(`https://api.telegram.org/bot${TEST_BOT_TOKEN}/sendMessage`, async ({ request }) => {
			const payload: { text: string } = await request.json();
			texts.push(payload.text);
			return options.failing === true
				? HttpResponse.json({ ok: false }, { status: 502 })
				: HttpResponse.json({ ok: true });
		}),
	);
	return texts;
}

/**
 * Answers intake deliveries with the given status (and headers), or fails the connection, and
 * records what the app received.
 */
export function recordIntake(
	status: number | "network-error",
	headers: Record<string, string> = {},
): Array<RecordedRequest> {
	return recordIntakeSequence([status], headers);
}

/** Like recordIntake, answering the nth delivery with the nth status (the last one repeats). */
export function recordIntakeSequence(
	statuses: Array<number | "network-error">,
	headers: Record<string, string> = {},
): Array<RecordedRequest> {
	const requests: Array<RecordedRequest> = [];
	network.use(
		http.post(`${TEST_APP_URL}/api/v1/intake/email`, async ({ request }) => {
			requests.push({ headers: request.headers, body: new TextDecoder().decode(await request.arrayBuffer()) });
			const status = statuses[Math.min(requests.length, statuses.length) - 1]!;
			return status === "network-error" ? HttpResponse.error() : new HttpResponse(null, { status, headers });
		}),
	);
	return requests;
}
