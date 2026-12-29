// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

import { createHash, randomBytes } from 'node:crypto';
import { chmod, mkdir, readFile, rename, writeFile } from 'node:fs/promises';
import http from 'node:http';
import { homedir } from 'node:os';
import { dirname, join } from 'node:path';

import { DRIVE_FILE_SCOPE } from '../../companion_web/js/api/sheetsAdapter.js';

const AUTH_URL = 'https://accounts.google.com/o/oauth2/v2/auth';
const TOKEN_URL = 'https://oauth2.googleapis.com/token';
const EXPIRY_MARGIN_MS = 60_000;

export const DEFAULT_CREDENTIALS_PATH = join(
  process.env.XDG_CONFIG_HOME || join(homedir(), '.config'),
  'threadlog-mcp',
  'credentials.json',
);

const NOT_SIGNED_IN =
  'ThreadLog is not signed in to Google. Ask the user to run the "login" command from android_journal/mcp_server/README.md.';

/** Reads the client ID and secret from the JSON file Google Cloud Console offers for a Desktop app client. */
export async function readClientFile(path) {
  const client = JSON.parse(await readFile(path, 'utf8')).installed;
  if (!client?.client_id || !client?.client_secret) {
    throw new Error('That file is not a "Desktop app" OAuth client. Create one in Google Cloud Console and download its JSON.');
  }
  return { clientId: client.client_id, clientSecret: client.client_secret };
}

/** Writes credentials so that only the current user can read them, replacing any earlier file atomically. */
export async function saveCredentials(credentials, path = DEFAULT_CREDENTIALS_PATH) {
  await mkdir(dirname(path), { recursive: true, mode: 0o700 });
  const temporary = `${path}.${process.pid}.tmp`;
  await writeFile(temporary, JSON.stringify(credentials, null, 2), { mode: 0o600 });
  await chmod(temporary, 0o600);
  await rename(temporary, path);
}

async function requestToken(fields, { fetchImpl = fetch, tokenUrl = TOKEN_URL } = {}) {
  const response = await fetchImpl(tokenUrl, { method: 'POST', body: new URLSearchParams(fields) });
  const data = await response.json().catch(() => ({}));
  if (!response.ok) {
    const error = new Error(`Google sign-in failed: ${data.error_description || data.error || response.status}`);
    error.code = data.error;
    throw error;
  }
  return data;
}

/**
 * Runs the OAuth 2.0 + PKCE sign-in for a desktop app, receiving the result on a temporary
 * loopback port, and returns credentials to pass to {@link saveCredentials}.
 *
 * @param {{ clientId: string, clientSecret: string }} client
 * @param {{ showUrl: (url: string) => void, fetchImpl?: typeof fetch, tokenUrl?: string }} options
 */
export async function signIn({ clientId, clientSecret }, { showUrl, ...tokenOptions }) {
  const verifier = randomBytes(32).toString('base64url');
  const state = randomBytes(16).toString('base64url');

  let settle;
  const result = new Promise((resolve, reject) => {
    settle = { resolve, reject };
  });
  const server = http.createServer((req, res) => {
    const params = new URL(req.url, 'http://127.0.0.1').searchParams;
    // Ignore favicon requests and anything that did not come from this sign-in.
    if (params.get('state') !== state) {
      res.writeHead(404).end();
      return;
    }
    res.writeHead(200, { 'Content-Type': 'text/plain; charset=utf-8', Connection: 'close' });
    if (params.get('code')) {
      res.end('Google sign-in received. Return to the terminal to see whether it worked.');
      settle.resolve(params.get('code'));
    } else {
      res.end('Google sign-in was not completed. You can close this tab.');
      settle.reject(new Error(`Google sign-in was not completed: ${params.get('error') || 'no code returned'}`));
    }
  });

  await new Promise((resolve, reject) => {
    server.once('error', reject);
    server.listen(0, '127.0.0.1', resolve);
  });
  try {
    const redirectUri = `http://127.0.0.1:${server.address().port}`;
    const query = new URLSearchParams({
      client_id: clientId,
      redirect_uri: redirectUri,
      response_type: 'code',
      scope: DRIVE_FILE_SCOPE,
      state,
      code_challenge: createHash('sha256').update(verifier).digest('base64url'),
      code_challenge_method: 'S256',
      access_type: 'offline',
      prompt: 'consent',
    });
    showUrl(`${AUTH_URL}?${query}`);

    const token = await requestToken(
      {
        client_id: clientId,
        client_secret: clientSecret,
        code: await result,
        code_verifier: verifier,
        grant_type: 'authorization_code',
        redirect_uri: redirectUri,
      },
      tokenOptions,
    );
    if (!token.scope?.split(' ').includes(DRIVE_FILE_SCOPE)) {
      throw new Error('Google Drive access was not granted. Sign in again and tick the Drive file permission.');
    }
    if (!token.refresh_token) {
      throw new Error('Google did not return a refresh token. Sign in again.');
    }
    return { clientId, clientSecret, refreshToken: token.refresh_token };
  } finally {
    server.close();
  }
}

/** Returns a function that supplies a valid access token, refreshing it when it is about to expire. */
export function createTokenSource({ credentialsPath = DEFAULT_CREDENTIALS_PATH, ...tokenOptions } = {}) {
  let cached = null;
  return async () => {
    if (cached && Date.now() < cached.expiresAtMs) return cached.accessToken;

    let credentials;
    try {
      credentials = JSON.parse(await readFile(credentialsPath, 'utf8'));
    } catch (error) {
      if (error.code === 'ENOENT') throw new Error(NOT_SIGNED_IN);
      throw error;
    }
    try {
      const token = await requestToken(
        {
          client_id: credentials.clientId,
          client_secret: credentials.clientSecret,
          refresh_token: credentials.refreshToken,
          grant_type: 'refresh_token',
        },
        tokenOptions,
      );
      cached = {
        accessToken: token.access_token,
        expiresAtMs: Date.now() + Number(token.expires_in ?? 3600) * 1000 - EXPIRY_MARGIN_MS,
      };
      return cached.accessToken;
    } catch (error) {
      if (error.code === 'invalid_grant') {
        throw new Error(`The Google sign-in has expired or was revoked. ${NOT_SIGNED_IN}`);
      }
      throw error;
    }
  };
}
