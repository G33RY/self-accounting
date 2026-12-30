const ENCODED_WORD = /=\?([^?]+)\?([BbQq])\?([^?]*)\?=/g;
// Whitespace between two adjacent encoded words is not part of the text (RFC 2047 section 6.2).
const BETWEEN_ENCODED_WORDS = /(\?=)\s+(=\?)/g;

/**
 * Decodes RFC 2047 encoded words in a header such as Subject, so alerts show
 * "Számla" instead of "=?UTF-8?Q?Sz=C3=A1mla?=". A word in a charset the runtime cannot decode
 * is left as it was: the alert stays readable enough and nothing is guessed.
 */
export function decodeMimeWords(header: string): string {
	return header.replace(BETWEEN_ENCODED_WORDS, "$1$2").replace(ENCODED_WORD, (word, charset: string, encoding: string, text: string) => {
		try {
			const bytes = encoding.toUpperCase() === "B" ? base64Bytes(text) : quotedPrintableBytes(text);
			return new TextDecoder(charset, { fatal: true }).decode(bytes);
		} catch {
			// Unknown charset or malformed encoding: keep the original word (see the doc comment).
			return word;
		}
	});
}

function base64Bytes(text: string): Uint8Array {
	return Uint8Array.from(atob(text), (char) => char.charCodeAt(0));
}

function quotedPrintableBytes(text: string): Uint8Array {
	const bytes: number[] = [];
	for (let i = 0; i < text.length; i++) {
		const char = text[i]!;
		if (char === "_") {
			bytes.push(0x20);
		} else if (char === "=" && /^[0-9A-Fa-f]{2}$/.test(text.slice(i + 1, i + 3))) {
			bytes.push(Number.parseInt(text.slice(i + 1, i + 3), 16));
			i += 2;
		} else {
			bytes.push(char.charCodeAt(0));
		}
	}
	return Uint8Array.from(bytes);
}
