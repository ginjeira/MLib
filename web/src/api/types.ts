export interface ServerErrorEnvelope {
  error: {
    code: string;
    message: string;
  };
}

export interface VersionResponse {
  version: string;
  format: number;
  capabilities?: string[];
}

export interface HealthResponse {
  status: string;
}

export interface ApiErrorEnvelope {
  code: string;
  message: string;
}

export type ApiErrorCode =
  | 'http_error'
  | 'network_error'
  | 'timeout'
  | 'aborted'
  | 'invalid_response'
  | 'unknown';

export class ApiError extends Error {
  readonly code: ApiErrorCode | string;
  readonly status: number | undefined;

  constructor(
    message: string,
    options: { code: ApiErrorCode | string; status?: number; cause?: unknown },
  ) {
    super(message, options.cause === undefined ? undefined : { cause: options.cause });
    this.name = 'ApiError';
    this.code = options.code;
    this.status = options.status;
  }
}

export function isApiError(error: unknown): error is ApiError {
  return error instanceof ApiError;
}
