// Structured JSON logs, so Workers Logs can filter on fields.
export function logInfo(message: string, fields: Record<string, unknown> = {}): void {
	console.log(JSON.stringify({ level: "info", message, ...fields }));
}

export function logError(message: string, fields: Record<string, unknown> = {}): void {
	console.error(JSON.stringify({ level: "error", message, ...fields }));
}

export function errorText(error: unknown): string {
	return error instanceof Error ? `${error.name}: ${error.message}` : String(error);
}
