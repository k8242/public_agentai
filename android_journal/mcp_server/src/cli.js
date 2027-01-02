#!/usr/bin/env node
// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

import { serveStdio } from '@modelcontextprotocol/server/stdio';

import { setDayStartHour } from '../../companion_web/js/ui/format.js';
import { createTokenSource, readClientFile, saveCredentials, signIn } from './googleAuth.js';
import { Journal } from './journal.js';
import { createServer } from './server.js';

const USAGE = `Usage:
  cli.js login <client JSON file>   Sign in to Google, once
  cli.js                            Run the MCP server on stdin and stdout`;

async function login(clientFile) {
  const credentials = await signIn(await readClientFile(clientFile), {
    showUrl: (url) => console.log(`Open this address in a browser on this computer:\n\n${url}\n`),
  });
  await saveCredentials(credentials);
  const { note_count } = await new Journal({ getAccessToken: createTokenSource() }).listTags();
  console.log(`Signed in. Found your journal, with ${note_count} notes that are not archived.`);
}

// Only needed if the app's "New day starts at" setting is not 3 AM.
setDayStartHour(process.env.THREADLOG_DAY_START_HOUR);

const [command, ...args] = process.argv.slice(2);
if (command === undefined) {
  const journal = new Journal({ getAccessToken: createTokenSource() });
  // Standard output carries the protocol, so problems go to standard error.
  serveStdio(() => createServer(journal), { onerror: (error) => console.error(error.message) });
} else if (command === 'login' && args.length === 1) {
  try {
    await login(args[0]);
  } catch (error) {
    console.error(error.message);
    process.exitCode = 1;
  }
} else {
  console.error(USAGE);
  process.exitCode = 1;
}
