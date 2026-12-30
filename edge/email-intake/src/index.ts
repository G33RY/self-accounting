import type { AppEndpoint, Envelope } from "../../shared/src/intake.ts";
import { deliverToApp, envelopeMetadata, markDelivered, pendingKey } from "../../shared/src/intake.ts";
import { errorText, logError, logInfo } from "../../shared/src/log.ts";
import { decodeMimeWords } from "../../shared/src/mime-words.ts";
import type { TelegramTarget } from "../../shared/src/telegram.ts";
import { sendTelegram } from "../../shared/src/telegram.ts";
import { retryPending } from "./retry.ts";

const SUBJECT_PREVIEW_LENGTH = 120;

export default {
	async email(message, env): Promise<void> {
		await handleIncomingEmail(message, env, new Date());
	},
	async scheduled(controller, env): Promise<void> {
		const run = await retryPending(env, new Date(controller.scheduledTime));
		logInfo("intake retry run", { ...run });
	},
} satisfies ExportedHandler<Env>;

/**
 * Order matters: the message is in R2 before anything else is attempted, so a failed delivery
 * never loses it; the scheduled retry (retry.ts) picks it up from there. If R2 itself fails, the
 * message is forwarded to the owner's fallback address.
 */
async function handleIncomingEmail(message: ForwardableEmailMessage, env: Env, receivedAt: Date): Promise<void> {
	const envelope: Envelope = { from: message.from, to: message.to };
	const subject = decodeMimeWords(message.headers.get("subject") ?? "(nincs tárgy)").slice(0, SUBJECT_PREVIEW_LENGTH);
	const telegram: TelegramTarget = { botToken: env.TELEGRAM_BOT_TOKEN, chatId: env.TELEGRAM_CHAT_ID };
	const sizeLimit = Number(env.MAX_MESSAGE_BYTES);
	const describe = `Feladó: ${envelope.from}\nTárgy: ${subject}`;

	if (message.rawSize > sizeLimit) {
		message.setReject(
			`Message too large for invoice intake: ${megabytes(message.rawSize)} MB, limit ${megabytes(sizeLimit)} MB. ` +
				`Az üzenet túl nagy a számlabefogadáshoz (max. ${megabytes(sizeLimit)} MB).`,
		);
		logInfo("rejected oversized email", { from: envelope.from, size: message.rawSize, limit: sizeLimit });
		await sendTelegram(
			telegram,
			`⚠️ Elutasítottam egy túl nagy e-mailt a ${envelope.to} címen (${megabytes(message.rawSize)} MB, ` +
				`a határ ${megabytes(sizeLimit)} MB). A küldő hibaüzenetet kapott.\n${describe}`,
		);
		return;
	}

	const raw = await new Response(message.raw).arrayBuffer();
	const key = pendingKey(receivedAt, crypto.randomUUID());
	const metadata = envelopeMetadata(envelope, receivedAt);

	try {
		await env.INTAKE.put(key, raw, {
			httpMetadata: { contentType: "message/rfc822" },
			customMetadata: metadata,
		});
	} catch (storeError) {
		await forwardToFallback(message, env, telegram, describe, errorText(storeError));
		return;
	}

	const app: AppEndpoint = {
		baseUrl: env.APP_URL,
		accessClientId: env.ACCESS_CLIENT_ID,
		accessClientSecret: env.ACCESS_CLIENT_SECRET,
	};
	const result = await deliverToApp(app, raw, envelope, key);
	if (result.ok) {
		await markDelivered(env.INTAKE, key, raw, metadata);
		logInfo("email delivered to app", { key, from: envelope.from, size: raw.byteLength });
		return;
	}

	// No alert here: the scheduled retry delivers it once the app is back, and tells the owner only
	// if the message is still pending after a day.
	logError("email delivery to app failed; kept pending for the scheduled retry", { key, reason: result.reason });
}

async function forwardToFallback(
	message: ForwardableEmailMessage,
	env: Env,
	telegram: TelegramTarget,
	describe: string,
	storeError: string,
): Promise<void> {
	logError("R2 write failed; forwarding to fallback address", { error: storeError });
	try {
		await message.forward(env.FALLBACK_FORWARD, new Headers({ "X-Accounting-Intake": "r2-write-failed" }));
	} catch (forwardError) {
		logError("fallback forward failed", { error: errorText(forwardError) });
		await sendTelegram(
			telegram,
			`🚨 Egy e-mailt sem az R2-be menteni, sem a tartalék címre továbbítani nem sikerült.\n${describe}\n` +
				`R2 hiba: ${storeError}\nTovábbítási hiba: ${errorText(forwardError)}\nA küldő kézbesítési hibát kap.`,
		);
		// Failing the handler makes Email Routing report the failure to the sender instead of
		// accepting a message that exists nowhere.
		throw forwardError;
	}
	await sendTelegram(
		telegram,
		`🚨 Egy e-mailt nem sikerült az R2-be menteni (${storeError}), ezért a tartalék címre továbbítottam. ` +
			`Kézzel kell feltölteni az appba.\n${describe}`,
	);
}

function megabytes(bytes: number): string {
	return (bytes / (1024 * 1024)).toFixed(1);
}
