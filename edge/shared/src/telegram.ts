import { errorText, logError } from "./log.ts";

export interface TelegramTarget {
	botToken: string;
	chatId: string;
}

const TELEGRAM_TIMEOUT_MS = 10_000;

/**
 * Sends a plain-text message (no parse_mode, so sender names and subjects need no escaping).
 * Returns whether Telegram accepted it; never throws, because an alert failure must not
 * abort mail handling. Callers that de-duplicate alerts use the result to retry next time.
 */
export async function sendTelegram(target: TelegramTarget, text: string): Promise<boolean> {
	try {
		const response = await fetch(`https://api.telegram.org/bot${target.botToken}/sendMessage`, {
			method: "POST",
			headers: { "Content-Type": "application/json" },
			body: JSON.stringify({ chat_id: target.chatId, text, disable_web_page_preview: true }),
			signal: AbortSignal.timeout(TELEGRAM_TIMEOUT_MS),
		});
		if (!response.ok) {
			// The token is part of the URL, so log only the status, never the request.
			logError("telegram send failed", { status: response.status });
			return false;
		}
		return true;
	} catch (error) {
		logError("telegram send failed", { error: errorText(error) });
		return false;
	}
}

export function budapestTime(date: Date): string {
	return date.toLocaleString("hu-HU", { timeZone: "Europe/Budapest" });
}
