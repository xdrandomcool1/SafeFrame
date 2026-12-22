import type { z } from 'zod';

/** An error a route answers with: the status and a stable code, never internals. */
export class HttpError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    /** Extra fields for the error body (e.g. serverTime on a stale signature). */
    readonly extra?: Record<string, unknown>,
  ) {
    super(code);
  }
}

export function parse<T>(schema: z.ZodType<T>, value: unknown): T {
  const r = schema.safeParse(value);
  if (!r.success) throw new HttpError(400, 'invalid_request');
  return r.data;
}
