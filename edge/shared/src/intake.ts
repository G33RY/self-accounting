import { errorText, logError } from "./log.ts";

/** The app behind Cloudflare Access, reached with the edge service token. */
export interface AppEndpoint {
	baseUrl: string;
	accessClientId: string;
	accessClientSecret: string;
}

export interface Envelope {
	from: string;
	to: string;
}

/** `status` is absent when no HTTP answer arrived (network error, timeout). */
export type DeliveryResult = { ok: true } | { ok: false; reason: string; status?: number };

export const PENDING_PREFIX = "intake/pending/";
export const DELIVERED_PREFIX = "intake/delivered/";

const DELIVERY_TIMEOUT_MS = 30_000;
// R2 custom metadata is capped at 2 KiB in total; envelope addresses are far shorter in practice.
const METADATA_VALUE_LIMIT = 512;

function accessHeaders(app: AppEndpoint): Record<string, string> {
	return {
		"CF-Access-Client-Id": app.accessClientId,
		"CF-Access-Client-Secret": app.accessClientSecret,
	};
}

/** `intake/pending/2026-12-27T14-05-09.123Z-<uuid>.eml`: sorts by arrival time. */
export function pendingKey(receivedAt: Date, id: string): string {
	return `${PENDING_PREFIX}${receivedAt.toISOString().replaceAll(":", "-")}-${id}.eml`;
}

export function deliveredKeyFor(pending: string): string {
	if (!pending.startsWith(PENDING_PREFIX)) {
		throw new Error(`not a pending intake key: ${pending}`);
	}
	return DELIVERED_PREFIX + pending.slice(PENDING_PREFIX.length);
}

export function envelopeMetadata(envelope: Envelope, receivedAt: Date): Record<string, string> {
	return {
		envelopeFrom: envelope.from.slice(0, METADATA_VALUE_LIMIT),
		envelopeTo: envelope.to.slice(0, METADATA_VALUE_LIMIT),
		receivedAt: receivedAt.toISOString(),
	};
}

export function envelopeFromMetadata(metadata: Record<string, string> | undefined): Envelope | null {
	const from = metadata?.["envelopeFrom"];
	const to = metadata?.["envelopeTo"];
	return from === undefined || to === undefined ? null : { from, to };
}

/**
 * Posts the raw message to the app. Only a 2xx counts as delivered: the app answers 202 once
 * the mail is stored, and retries its processing itself. Anything else (Access login redirect,
 * 4xx, 5xx, timeout) leaves the message pending for the scheduled retry. The app keeps one mail
 * per intake key (also sent as the Idempotency-Key), so a repeated delivery is harmless.
 */
export async function deliverToApp(
	app: AppEndpoint,
	raw: ArrayBuffer,
	envelope: Envelope,
	intakeKey: string,
): Promise<DeliveryResult> {
	try {
		const response = await fetch(`${app.baseUrl}/api/v1/intake/email`, {
			method: "POST",
			headers: {
				...accessHeaders(app),
				"Content-Type": "message/rfc822",
				"X-Envelope-From": envelope.from,
				"X-Envelope-To": envelope.to,
				"X-Intake-Key": intakeKey,
				// The same key, so the app's idempotency layer replays a retried delivery's answer.
				"Idempotency-Key": intakeKey,
			},
			body: raw,
			// Access answers an unauthorised request with a redirect to its login page.
			redirect: "manual",
			signal: AbortSignal.timeout(DELIVERY_TIMEOUT_MS),
		});
		// The body is not needed; cancel it so the connection is released.
		await response.body?.cancel();
		if (response.status >= 200 && response.status < 300) {
			return { ok: true };
		}
		return { ok: false, reason: `HTTP ${response.status}`, status: response.status };
	} catch (error) {
		return { ok: false, reason: errorText(error) };
	}
}

/**
 * Moves a delivered message from pending to delivered. R2 has no rename, so this copies and
 * then deletes. If the delete fails the message stays pending too and is delivered again later,
 * which the app's de-duplication absorbs; losing it would not be.
 */
export async function markDelivered(
	bucket: R2Bucket,
	key: string,
	raw: ArrayBuffer,
	customMetadata: Record<string, string>,
): Promise<boolean> {
	try {
		await bucket.put(deliveredKeyFor(key), raw, {
			httpMetadata: { contentType: "message/rfc822" },
			customMetadata: { ...customMetadata, deliveredAt: new Date().toISOString() },
		});
		await bucket.delete(key);
		return true;
	} catch (error) {
		logError("could not move delivered intake object", { key, error: errorText(error) });
		return false;
	}
}
