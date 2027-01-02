# ThreadLog MCP server

Lets an assistant that supports the [Model Context Protocol](https://modelcontextprotocol.io), such as Claude Desktop or Claude Code, search your journal and add notes to it.

It runs on your computer and works from the `ThreadLog Backup` Google Sheet your phone syncs with, so the phone doesn't need to be nearby. Notes the phone hasn't synced yet are missing, and notes an assistant adds reach the phone at its next sync.

| Tool | What it does |
| :--- | :--- |
| `search_notes` | Search by words, tag, date, TODO state and priority |
| `get_note` | Read one note with its replies |
| `list_tags` | List tags with their note and TODO counts |
| `add_note` | Add a note, TODO or reply |

There is no tool to edit or delete notes. `add_note` only appends rows to the sheet and updates its sync record.

## Privacy

Whatever the assistant reads is sent to the company that runs it. For Claude, that is Anthropic. Archived notes are searched only when the assistant asks for them. Images are never read.

The sign-in is stored unencrypted in `~/.config/threadlog-mcp/credentials.json`, readable only by your user account. It can reach only the Drive files ThreadLog created. To revoke it, remove the app at [myaccount.google.com/connections](https://myaccount.google.com/connections) and delete that file.

## Set up

You need [Node.js](https://nodejs.org) 22 or later, this repository on your computer, and Google sync already working in the app.

1. In [Google Cloud Console → Clients](https://console.cloud.google.com/auth/clients), choose **the same project the app uses**, because Google lets a client see the sheet only within that project. Create a client of type **Desktop app** and download its JSON file. Keep it out of this repository.

2. In [Audience](https://console.cloud.google.com/auth/audience), check the publishing status. While it is **Testing**, Google ends the sign-in after 7 days. **In production** avoids that.

3. Install and sign in:

   ```bash
   cd android_journal/mcp_server
   npm install --omit=dev
   node src/cli.js login ~/Downloads/client_secret_XXXX.json
   ```

   Open the address it prints. When it reports how many notes it found, delete the downloaded JSON file.

4. Connect your assistant, using the full path to `cli.js`.

   **Claude Code:**

   ```bash
   claude mcp add --scope user threadlog -- node "$PWD/src/cli.js"
   ```

   **Claude Desktop:** open Settings → Developer → Edit Config, add this, and restart the app:

   ```json
   {
     "mcpServers": {
       "threadlog": {
         "command": "node",
         "args": ["/full/path/to/android_journal/mcp_server/src/cli.js"]
       }
     }
   }
   ```

Then try "What are my open TODOs in ThreadLog?"

The Claude phone app and claude.ai can't use this server, because it runs only on your computer.

## When a day starts

Notes written before 3 AM are dated the day before, as in the app. If you changed **New day starts at** in the app's settings, set the `THREADLOG_DAY_START_HOUR` environment variable for this server to the same hour, from `0` (midnight) to `6`.

## Development

The server reuses the sheet parsing and note creation in `companion_web/js/api/`, so changes there can affect it. Tests run against an in-memory stand-in for Google:

```bash
npm install
npm test
```
