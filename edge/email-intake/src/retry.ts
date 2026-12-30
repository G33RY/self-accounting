import type { AppEndpoint, DeliveryResult } from "../../shared/src/intake.ts";
import { deliverToApp, envelopeFromMetadata, markDelivered, PENDING_PREFIX } from "../../shared/src/intake.ts";
import { errorText, logError } from "../../shared/src/log.ts";
import type { TelegramTarget } from "../../shared/src/telegram.ts";
import { budapestTime, sendTelegram } from "../../shared/src/telegram.ts";

const MINUTE_MS = 60_000;
const HOUR_MS = 60 * MINUTE_MS;
/** Custom metadata set once the owner has been told a message is stuck; it is never told twice. */
export const STUCK_ALERTED_AT = "stuckAlertedAt";
// Each stuck object costs a get and a put, so a run stays well inside the Workers subrequest limit.
const MAX_STUCK_ALERTS_PER_RUN = 10;
const LIST_LIMIT = 1000;

export interface RetryRun {
	attempted: number;
	delivered: number;
	stillPending: number;
	newlyStuck: number;
}

interface PendingObject {
	key: string;
	uploaded: Date;
	customMetadata: Record<string, string>;
	/** Why this run's delivery attempt failed; absent when it was not attempted. */
	failure?: string;
}

/**
 * Retries delivering pending intake messages. Only messages older than REDELIVER_AFTER_MINUTES
 * are tried, so a message still being handled by the email handler is left alone; at most
 * MAX_REDELIVERIES_PER_RUN per run, oldest first. A failure that says the app itself is
 * unavailable (no answer, a redirect to the Access login, a 5xx) ends the run's attempts; a 4xx
 * concerns that one message, so the next one is still tried.
 *
 * Messages pending longer than STUCK_ALERT_AFTER_HOURS are reported once each over Telegram.
 */
export async function retryPending(env: Env, now: Date): Promise<RetryRun> {
	const app: AppEndpoint = {
		baseUrl: env.APP_URL,
		accessClientId: env.ACCESS_CLIENT_ID,
		accessClientSecret: env.ACCESS_CLIENT_SECRET,
	};
	const retryBefore = now.getTime() - Number(env.REDELIVER_AFTER_MINUTES) * MINUTE_MS;
	const stuckBefore = now.getTime() - Number(env.STUCK_ALERT_AFTER_HOURS) * HOUR_MS;
	const maxAttempts = Number(env.MAX_REDELIVERIES_PER_RUN);

	const listing = await env.INTAKE.list({ prefix: PENDING_PREFIX, limit: LIST_LIMIT, include: ["customMetadata"] });
	if (listing.truncated) {
		logError("more pending intake messages than one listing returns; the rest wait for later runs", {});
	}
	const due: Array<PendingObject> = listing.objects
		.filter((object) => object.uploaded.getTime() <= retryBefore)
		.sort((a, b) => a.uploaded.getTime() - b.uploaded.getTime())
		.map((object) => ({ key: object.key, uploaded: object.uploaded, customMetadata: object.customMetadata ?? {} }));

	let attempted = 0;
	let delivered = 0;
	let appUnavailable = false;
	const stillPending: Array<PendingObject> = [];
	for (const pending of due) {
		if (appUnavailable || attempted >= maxAttempts) {
			stillPending.push(pending);
			continue;
		}
		attempted++;
		const result = await redeliver(env.INTAKE, app, pending.key);
		if (result === "gone" || result === "delivered") {
			delivered += result === "delivered" ? 1 : 0;
			continue;
		}
		logError("intake redelivery failed", { key: pending.key, reason: result.reason });
		appUnavailable = result.status === undefined || result.status < 400 || result.status >= 500;
		stillPending.push({ ...pending, failure: result.reason });
	}

	const stuck = stillPending
		.filter(
			(pending) => pending.uploaded.getTime() <= stuckBefore && pending.customMetadata[STUCK_ALERTED_AT] === undefined,
		)
		.slice(0, MAX_STUCK_ALERTS_PER_RUN);
	const telegram: TelegramTarget = { botToken: env.TELEGRAM_BOT_TOKEN, chatId: env.TELEGRAM_CHAT_ID };
	const newlyStuck = await reportStuck(env.INTAKE, telegram, stuck, now);

	return {
		attempted,
		delivered,
		stillPending: listing.objects.length - delivered,
		newlyStuck,
	};
}

async function redeliver(
	bucket: R2Bucket,
	app: AppEndpoint,
	key: string,
): Promise<"delivered" | "gone" | Extract<DeliveryResult, { ok: false }>> {
	const object = await bucket.get(key);
	if (object === null) {
		return "gone"; // Moved by an overlapping run between list and get.
	}
	const raw = await object.arrayBuffer();
	const envelope = envelopeFromMetadata(object.customMetadata);
	if (envelope === null) {
		return { ok: false, reason: "hiányzik a boríték (feladó/címzett) metaadata", status: 400 };
	}
	const result = await deliverToApp(app, raw, envelope, key);
	if (!result.ok) {
		return result;
	}
	// If the move fails the message is delivered again later; the app de-duplicates it.
	await markDelivered(bucket, key, raw, object.customMetadata ?? {});
	return "delivered";
}

/**
 * One Telegram message for all newly stuck objects of this run. Only after Telegram accepted it
 * is each object marked, so a failed alert is sent again on the next run.
 */
async function reportStuck(
	bucket: R2Bucket,
	telegram: TelegramTarget,
	stuck: Array<PendingObject>,
	now: Date,
): Promise<number> {
	if (stuck.length === 0) {
		return 0;
	}
	const lines = stuck.map(
		(pending) =>
			`• ${budapestTime(pending.uploaded)} – ${pending.customMetadata["envelopeFrom"] ?? "?"}` +
			(pending.failure === undefined ? "" : ` (utolsó hiba: ${pending.failure})`) +
			`\n  ${pending.key}`,
	);
	const sent = await sendTelegram(
		telegram,
		`⚠️ ${stuck.length} beérkezett e-mailt több mint egy napja nem sikerül átadni az appnak. ` +
			`Az R2-ben (accounting bucket, intake/pending/) megvannak, és 15 percenként újrapróbálom; róluk többször nem szólok.\n` +
			lines.join("\n"),
	);
	if (!sent) {
		return 0;
	}
	let marked = 0;
	for (const pending of stuck) {
		if (await markStuckAlerted(bucket, pending.key, now)) {
			marked++;
		}
	}
	return marked;
}

/**
 * R2 cannot change metadata in place, so the object is written again with the flag added. The
 * write is conditional on the object being unchanged, so a message delivered (and deleted) in
 * the meantime is not brought back.
 */
async function markStuckAlerted(bucket: R2Bucket, key: string, now: Date): Promise<boolean> {
	try {
		const object = await bucket.get(key);
		if (object === null) {
			return false;
		}
		const written = await bucket.put(key, await object.arrayBuffer(), {
			onlyIf: { etagMatches: object.etag },
			httpMetadata: object.httpMetadata,
			customMetadata: { ...object.customMetadata, [STUCK_ALERTED_AT]: now.toISOString() },
		});
		return written !== null;
	} catch (error) {
		logError("could not mark a stuck intake message as reported", { key, error: errorText(error) });
		return false;
	}
}
