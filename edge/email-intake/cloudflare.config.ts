import { bindings, defineConfig, triggers } from "cf/config";
import * as entrypoint from "./src/index.ts" with { type: "cf-worker" };

// cloudflare.config.ts is evaluated by Node; the Worker's own types do not include it.
declare const process: { env: Record<string, string | undefined> };

/**
 * A deployment setting from the environment (deploy/deploy-email-worker.sh sets them from your
 * deploy.env). Required for a deploy (mode "production"); tests, local development and type
 * generation get the fictional example instead.
 */
function setting(name: string, example: string, mode: string | undefined): string {
	const value = process.env[name];
	if (value) {
		return value;
	}
	if (mode === "production") {
		throw new Error(`${name} is required to build or deploy the Worker (docs/deploy.md)`);
	}
	return example;
}

export default defineConfig(({ mode }) => ({
	worker: {
		name: "accounting-email-intake",
		// The newest date the pinned local runtime (miniflare 5.20261217) supports, so tests run
		// with the same runtime behaviour as production.
		compatibilityDate: "2026-12-17",
		entrypoint,
		workersDev: false,
		previewUrls: false,
		observability: {
			enabled: true,
			logs: { enabled: true },
			traces: { enabled: true, headSamplingRate: 1 },
		},
		env: {
			// The app's public URL, e.g. https://accounting.example.com.
			APP_URL: bindings.text(setting("EMAIL_INTAKE_APP_URL", "https://accounting.example.com", mode)),
			// Email Routing accepts up to 25 MiB; the app must accept at least this much.
			MAX_MESSAGE_BYTES: bindings.text("20971520"),
			// The scheduled retry: at most this many deliveries per run, so one run stays far below the
			// Workers subrequest limit.
			MAX_REDELIVERIES_PER_RUN: bindings.text("5"),
			// Only messages at least this old are retried, so the email handler's own attempt finishes first.
			REDELIVER_AFTER_MINUTES: bindings.text("5"),
			// A message still pending after this long is reported over Telegram, once.
			STUCK_ALERT_AFTER_HOURS: bindings.text("24"),
			INTAKE: bindings.r2({ name: "accounting" }),
			ACCESS_CLIENT_ID: bindings.secret(),
			ACCESS_CLIENT_SECRET: bindings.secret(),
			TELEGRAM_BOT_TOKEN: bindings.secret(),
			TELEGRAM_CHAT_ID: bindings.secret(),
			// A verified Email Routing destination (the owner's mailbox); a secret only to keep the
			// private address out of the repository.
			FALLBACK_FORWARD: bindings.secret(),
		},
		// Deploying this creates the Email Routing rule <intake address> → this Worker. Deploy only
		// after the owner approved the change to the domain's mail routing (docs/deploy.md).
		triggers: [
			triggers.email({ addresses: [setting("EMAIL_INTAKE_ADDRESS", "invoices@example.com", mode)] }),
			// Retries messages left in intake/pending/ (src/retry.ts).
			triggers.scheduled({ schedule: "*/15 * * * *" }),
		],
	},
}));
