// Copyright (c) 2026 k8242
// SPDX-License-Identifier: MIT

/**
 * Zero-dependency offline backup codecs for the ThreadLog Stage 3 Web App:
 *  - RFC 4180 CSV (`Entries` tab)
 *  - ThreadLog `.zip` (`manifest.json` + `workbook.json` + `media/*`)
 *  - OOXML `.xlsx` (`Entries`, `TagTree`, `SyncMeta`)
 *  - Raw `workbook.json`
 *
 * Compatible with Android `CsvBackupCodec`, `ZipJsonMediaCodec`, and `XlsxBackupCodec`.
 */

import {
  PROVENANCE_GENERATOR,
  PROVENANCE_LICENSE,
  PROVENANCE_SCHEMA_ORIGIN,
  PROVENANCE_UPSTREAM_URL,
  SCHEMA_VERSION,
  TAB_ENTRIES,
  TAB_SYNC_META,
  TAB_TAG_TREE,
  entriesToTableRows,
  metaToTableRows,
  sha256Hex,
  synthesizeTagTreeFromEntries,
  tableRowsToEntries,
  tableRowsToMeta,
  tableRowsToWorkbook,
  tagsToTableRows,
} from './workbook.js';

export const MAX_MEDIA_BYTES = 655_360; // 640 KiB ceiling

/* ==================== RFC 4180 CSV Codec ==================== */

function escapeCsvField(value) {
  const s = String(value ?? '');
  if (!/[",\n\r]/.test(s)) return s;
  return `"${s.replace(/"/g, '""')}"`;
}

export function encodeCsvTable(rows) {
  return (rows || [])
    .map((row) => (row || []).map(escapeCsvField).join(','))
    .join('\r\n') + ((rows || []).length > 0 ? '\r\n' : '');
}

export function parseCsvTable(input) {
  const cleaned = String(input ?? '').replace(/^\uFEFF/, '');
  if (!cleaned) return [];

  const rows = [];
  let currentRow = [];
  let field = '';
  let inQuotes = false;
  let fieldStartedWithQuote = false;
  let i = 0;

  while (i < cleaned.length) {
    const ch = cleaned[i];
    if (inQuotes) {
      if (ch === '"') {
        if (i + 1 < cleaned.length && cleaned[i + 1] === '"') {
          field += '"';
          i += 2;
        } else {
          inQuotes = false;
          i += 1;
        }
      } else {
        field += ch;
        i += 1;
      }
    } else if (ch === '"' && field.length === 0 && !fieldStartedWithQuote) {
      inQuotes = true;
      fieldStartedWithQuote = true;
      i += 1;
    } else if (ch === ',') {
      currentRow.push(field);
      field = '';
      fieldStartedWithQuote = false;
      i += 1;
    } else if (ch === '\r' || ch === '\n') {
      currentRow.push(field);
      rows.push(currentRow);
      currentRow = [];
      field = '';
      fieldStartedWithQuote = false;
      if (ch === '\r' && i + 1 < cleaned.length && cleaned[i + 1] === '\n') {
        i += 2;
      } else {
        i += 1;
      }
    } else {
      field += ch;
      i += 1;
    }
  }

  if (field.length > 0 || currentRow.length > 0 || fieldStartedWithQuote) {
    currentRow.push(field);
    rows.push(currentRow);
  }

  return rows;
}

export function encodeCsvWorkbook(workbook) {
  const rows = entriesToTableRows(workbook?.entries || []);
  return encodeCsvTable(rows);
}

export async function decodeCsvWorkbook(csvText) {
  const table = parseCsvTable(csvText);
  const entries = tableRowsToEntries(table);
  const tags = synthesizeTagTreeFromEntries(entries);
  const meta = await tableRowsToMeta([], entries, tags);
  return { entries, tags, meta };
}

/* ==================== Pure-JS ZIP Reader / Writer ==================== */

const CRC32_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let i = 0; i < 256; i += 1) {
    let c = i;
    for (let j = 0; j < 8; j += 1) {
      c = (c & 1) !== 0 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    }
    table[i] = c >>> 0;
  }
  return table;
})();

function crc32(bytes) {
  let c = 0xffffffff;
  for (let i = 0; i < bytes.length; i += 1) {
    c = CRC32_TABLE[(c ^ bytes[i]) & 0xff] ^ (c >>> 8);
  }
  return (c ^ 0xffffffff) >>> 0;
}

async function inflateRaw(compressed) {
  if (typeof globalThis.DecompressionStream === 'undefined') {
    throw new Error('DecompressionStream is not supported in this environment');
  }
  const ds = new globalThis.DecompressionStream('deflate-raw');
  const writer = ds.writable.getWriter();
  const writePromise = writer.write(compressed).then(() => writer.close());
  const reader = ds.readable.getReader();
  const chunks = [];
  let total = 0;
  while (true) {
    const { value, done } = await reader.read();
    if (done) break;
    chunks.push(value);
    total += value.byteLength;
  }
  await writePromise;
  const out = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    out.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return out;
}

async function deflateRaw(plain) {
  if (typeof globalThis.CompressionStream === 'undefined') {
    return null;
  }
  const cs = new globalThis.CompressionStream('deflate-raw');
  const writer = cs.writable.getWriter();
  const writePromise = writer.write(plain).then(() => writer.close());
  const reader = cs.readable.getReader();
  const chunks = [];
  let total = 0;
  while (true) {
    const { value, done } = await reader.read();
    if (done) break;
    chunks.push(value);
    total += value.byteLength;
  }
  await writePromise;
  const out = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    out.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return out;
}

/**
 * Rejects absolute paths, backslash separators, null bytes, and `..` traversal segments.
 * @param {string} name
 */
export function validateSafeZipEntryName(name) {
  if (!name || typeof name !== 'string') {
    throw new Error('Invalid empty ZIP entry name');
  }
  if (name.includes('\0') || name.includes('\\') || name.startsWith('/')) {
    throw new Error(`Unsafe ZIP entry path rejected: ${name}`);
  }
  const segments = name.split('/');
  if (segments.some((seg) => seg === '..')) {
    throw new Error(`Zip-slip path traversal rejected: ${name}`);
  }
}

/**
 * Read all non-directory entries from a ZIP buffer (supports Store=0 and Deflate=8).
 * @param {Uint8Array|ArrayBuffer} input
 * @returns {Promise<Map<string, Uint8Array>>}
 */
export async function readZipEntries(input) {
  const bytes = input instanceof Uint8Array ? input : new Uint8Array(input);
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);

  // Locate End of Central Directory (EOCD) signature 0x06054b50 from end of buffer.
  let eocdOffset = -1;
  const minOffset = Math.max(0, bytes.length - 65557);
  for (let i = bytes.length - 22; i >= minOffset; i -= 1) {
    if (view.getUint32(i, true) === 0x06054b50) {
      eocdOffset = i;
      break;
    }
  }
  if (eocdOffset === -1) {
    throw new Error('Invalid ZIP archive: End of Central Directory not found');
  }

  const totalEntries = view.getUint16(eocdOffset + 10, true);
  const centralDirOffset = view.getUint32(eocdOffset + 16, true);
  const decoder = new TextDecoder('utf-8');
  const result = new Map();

  let cursor = centralDirOffset;
  for (let idx = 0; idx < totalEntries; idx += 1) {
    if (cursor + 46 > bytes.length || view.getUint32(cursor, true) !== 0x02014b50) {
      throw new Error('Invalid ZIP central directory header');
    }
    const compressionMethod = view.getUint16(cursor + 10, true);
    const compressedSize = view.getUint32(cursor + 20, true);
    const fileNameLen = view.getUint16(cursor + 28, true);
    const extraLen = view.getUint16(cursor + 30, true);
    const commentLen = view.getUint16(cursor + 32, true);
    const localHeaderOffset = view.getUint32(cursor + 42, true);

    const nameBytes = bytes.subarray(cursor + 46, cursor + 46 + fileNameLen);
    const name = decoder.decode(nameBytes);
    cursor += 46 + fileNameLen + extraLen + commentLen;

    validateSafeZipEntryName(name);
    if (name.endsWith('/')) continue;

    if (localHeaderOffset + 30 > bytes.length || view.getUint32(localHeaderOffset, true) !== 0x04034b50) {
      throw new Error(`Invalid ZIP local file header for ${name}`);
    }
    const localNameLen = view.getUint16(localHeaderOffset + 26, true);
    const localExtraLen = view.getUint16(localHeaderOffset + 28, true);
    const dataStart = localHeaderOffset + 30 + localNameLen + localExtraLen;
    const dataEnd = dataStart + compressedSize;
    if (dataEnd > bytes.length) {
      throw new Error(`Truncated ZIP entry data for ${name}`);
    }

    const rawSlice = bytes.subarray(dataStart, dataEnd);
    let content;
    if (compressionMethod === 0) {
      content = new Uint8Array(rawSlice);
    } else if (compressionMethod === 8) {
      content = await inflateRaw(rawSlice);
    } else {
      throw new Error(`Unsupported ZIP compression method ${compressionMethod} for ${name}`);
    }
    result.set(name, content);
  }

  return result;
}

/**
 * Create a valid ZIP byte array from an array of `{ name: string, data: Uint8Array|string }` entries.
 * Uses Deflate-Raw when supported & smaller, otherwise Store (method 0).
 *
 * @param {Array<{ name: string, data: Uint8Array|string }>} entries
 * @returns {Promise<Uint8Array>}
 */
export async function createZipBytes(entries) {
  const encoder = new TextEncoder();
  const localParts = [];
  const centralParts = [];
  let offset = 0;

  for (const entry of entries) {
    validateSafeZipEntryName(entry.name);
    const nameBytes = encoder.encode(entry.name);
    const plain = typeof entry.data === 'string' ? encoder.encode(entry.data) : entry.data;
    const checksum = crc32(plain);

    let method = 0;
    let payload = plain;
    if (plain.length > 64) {
      try {
        const deflated = await deflateRaw(plain);
        if (deflated && deflated.length < plain.length) {
          method = 8;
          payload = deflated;
        }
      } catch {
        // Fall back to Store method 0.
      }
    }

    const localHeader = new Uint8Array(30 + nameBytes.length);
    const lv = new DataView(localHeader.buffer);
    lv.setUint32(0, 0x04034b50, true); // Local file header signature
    lv.setUint16(4, 20, true); // Version needed
    lv.setUint16(6, 0x0800, true); // UTF-8 filename flag
    lv.setUint16(8, method, true);
    lv.setUint16(10, 0, true); // mod time
    lv.setUint16(12, 0x5821, true); // mod date
    lv.setUint32(14, checksum, true);
    lv.setUint32(18, payload.length, true);
    lv.setUint32(22, plain.length, true);
    lv.setUint16(26, nameBytes.length, true);
    lv.setUint16(28, 0, true);
    localHeader.set(nameBytes, 30);

    const centralHeader = new Uint8Array(46 + nameBytes.length);
    const cv = new DataView(centralHeader.buffer);
    cv.setUint32(0, 0x02014b50, true); // Central directory signature
    cv.setUint16(4, 20, true);
    cv.setUint16(6, 20, true);
    cv.setUint16(8, 0x0800, true);
    cv.setUint16(10, method, true);
    cv.setUint16(12, 0, true);
    cv.setUint16(14, 0x5821, true);
    cv.setUint32(16, checksum, true);
    cv.setUint32(20, payload.length, true);
    cv.setUint32(24, plain.length, true);
    cv.setUint16(28, nameBytes.length, true);
    cv.setUint16(30, 0, true);
    cv.setUint16(32, 0, true);
    cv.setUint16(34, 0, true);
    cv.setUint16(36, 0, true);
    cv.setUint32(38, 0, true);
    cv.setUint32(42, offset, true);
    centralHeader.set(nameBytes, 46);

    localParts.push(localHeader, payload);
    centralParts.push(centralHeader);
    offset += localHeader.length + payload.length;
  }

  const centralDirOffset = offset;
  let centralDirSize = 0;
  for (const part of centralParts) centralDirSize += part.length;

  const eocd = new Uint8Array(22);
  const ev = new DataView(eocd.buffer);
  ev.setUint32(0, 0x06054b50, true);
  ev.setUint16(4, 0, true);
  ev.setUint16(6, 0, true);
  ev.setUint16(8, entries.length, true);
  ev.setUint16(10, entries.length, true);
  ev.setUint32(12, centralDirSize, true);
  ev.setUint32(16, centralDirOffset, true);
  ev.setUint16(20, 0, true);

  const totalSize = centralDirOffset + centralDirSize + eocd.length;
  const out = new Uint8Array(totalSize);
  let pos = 0;
  for (const part of localParts) {
    out.set(part, pos);
    pos += part.length;
  }
  for (const part of centralParts) {
    out.set(part, pos);
    pos += part.length;
  }
  out.set(eocd, pos);
  return out;
}

/* ==================== ThreadLog ZIP (JSON + Media) Codec ==================== */

function inferMimeFromFilename(filename) {
  const lower = String(filename ?? '').toLowerCase();
  if (lower.endsWith('.png')) return 'image/png';
  if (lower.endsWith('.webp')) return 'image/webp';
  return 'image/jpeg';
}

/**
 * Encode a ThreadLog `.zip` backup (`manifest.json`, `workbook.json`, and `media/<name>`).
 * @param {Object} workbook
 * @param {Map<string, { bytes: Uint8Array, mimeType?: string, filename?: string }>} [mediaBySha256]
 * @returns {Promise<Uint8Array>}
 */
export async function encodeZipBackup(workbook, mediaBySha256 = new Map()) {
  const manifest = {
    generator: PROVENANCE_GENERATOR,
    schemaOrigin: PROVENANCE_SCHEMA_ORIGIN,
    upstream: PROVENANCE_UPSTREAM_URL,
    license: PROVENANCE_LICENSE,
    schemaVersion: workbook?.meta?.schemaVersion ?? SCHEMA_VERSION,
  };

  const zipEntries = [
    { name: 'manifest.json', data: JSON.stringify(manifest, null, 2) },
    { name: 'workbook.json', data: JSON.stringify(workbook, null, 2) },
  ];

  const added = new Set();
  for (const [sha, item] of mediaBySha256.entries()) {
    if (!item?.bytes || item.bytes.length === 0) continue;
    const ext =
      item.mimeType === 'image/png' ? 'png' : item.mimeType === 'image/webp' ? 'webp' : 'jpg';
    const base = (item.filename || `${sha}.${ext}`).split('/').pop();
    const path = `media/${base}`;
    if (added.has(path)) continue;
    added.add(path);
    zipEntries.push({ name: path, data: item.bytes });
  }

  return createZipBytes(zipEntries);
}

/**
 * Decode a ThreadLog `.zip` backup into `{ workbook, mediaBySha256 }`.
 * @param {Uint8Array|ArrayBuffer} input
 * @returns {Promise<{ workbook: Object, mediaBySha256: Map<string, { bytes: Uint8Array, mimeType: string, filename: string, sha256: string }> }>}
 */
export async function decodeZipBackup(input) {
  const files = await readZipEntries(input);
  const workbookBytes = files.get('workbook.json');
  if (!workbookBytes) {
    throw new Error('ZIP archive does not contain workbook.json');
  }
  const workbook = JSON.parse(new TextDecoder('utf-8').decode(workbookBytes));
  const mediaBySha256 = new Map();

  for (const [name, bytes] of files.entries()) {
    if (!name.startsWith('media/')) continue;
    if (bytes.length > MAX_MEDIA_BYTES) {
      throw new Error(`Media entry ${name} exceeds 640 KiB ceiling (${bytes.length} bytes)`);
    }
    const sha256 = await sha256Hex(bytes);
    mediaBySha256.set(sha256, {
      bytes,
      mimeType: inferMimeFromFilename(name),
      filename: name,
      sha256,
    });
  }

  return { workbook, mediaBySha256 };
}

/* ==================== OOXML .xlsx Codec (Zero Dependencies) ==================== */

function escapeXml(str) {
  return String(str ?? '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;');
}

function unescapeXml(str) {
  return String(str ?? '')
    .replace(/&#x([0-9a-fA-F]+);/g, (_m, hex) => String.fromCodePoint(parseInt(hex, 16)))
    .replace(/&#(\d+);/g, (_m, dec) => String.fromCodePoint(parseInt(dec, 10)))
    .replace(/&apos;/g, "'")
    .replace(/&quot;/g, '"')
    .replace(/&gt;/g, '>')
    .replace(/&lt;/g, '<')
    .replace(/&amp;/g, '&');
}

function columnIndexToLetters(index) {
  let n = index + 1;
  let out = '';
  while (n > 0) {
    const rem = (n - 1) % 26;
    out = String.fromCharCode(65 + rem) + out;
    n = Math.floor((n - 1) / 26);
  }
  return out;
}

function cellRefToColumnIndex(ref) {
  const letters = String(ref || '').replace(/[0-9]+$/g, '').toUpperCase();
  let col = 0;
  for (let i = 0; i < letters.length; i += 1) {
    col = col * 26 + (letters.charCodeAt(i) - 64);
  }
  return Math.max(0, col - 1);
}

function buildWorksheetXml(rows) {
  const rowXml = (rows || [])
    .map((row, rIdx) => {
      const cells = (row || [])
        .map((val, cIdx) => {
          const ref = `${columnIndexToLetters(cIdx)}${rIdx + 1}`;
          const text = escapeXml(val);
          return `<c r="${ref}" t="inlineStr"><is><t xml:space="preserve">${text}</t></is></c>`;
        })
        .join('');
      return `<row r="${rIdx + 1}">${cells}</row>`;
    })
    .join('');

  return (
    `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>` +
    `<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">` +
    `<sheetData>${rowXml}</sheetData></worksheet>`
  );
}

/**
 * Encode a 3-sheet ThreadLog `.xlsx` workbook (`Entries`, `TagTree`, `SyncMeta`).
 * @param {Object} workbook
 * @returns {Promise<Uint8Array>}
 */
export async function encodeXlsxWorkbook(workbook) {
  const contentTypes = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
  <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
  <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
  <Override PartName="/xl/worksheets/sheet2.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
  <Override PartName="/xl/worksheets/sheet3.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
</Types>`;

  const rootRels = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
</Relationships>`;

  const workbookXml = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
  <sheets>
    <sheet name="${TAB_ENTRIES}" sheetId="1" r:id="rId1"/>
    <sheet name="${TAB_TAG_TREE}" sheetId="2" r:id="rId2"/>
    <sheet name="${TAB_SYNC_META}" sheetId="3" r:id="rId3"/>
  </sheets>
</workbook>`;

  const workbookRels = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
  <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet2.xml"/>
  <Relationship Id="rId3" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet3.xml"/>
  <Relationship Id="rId4" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
</Relationships>`;

  const stylesXml = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
  <fonts count="1"><font><sz val="11"/><name val="Calibri"/></font></fonts>
  <fills count="1"><fill><patternFill patternType="none"/></fill></fills>
  <borders count="1"><border/></borders>
  <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
  <cellXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/></cellXfs>
</styleSheet>`;

  return createZipBytes([
    { name: '[Content_Types].xml', data: contentTypes },
    { name: '_rels/.rels', data: rootRels },
    { name: 'xl/workbook.xml', data: workbookXml },
    { name: 'xl/_rels/workbook.xml.rels', data: workbookRels },
    { name: 'xl/styles.xml', data: stylesXml },
    { name: 'xl/worksheets/sheet1.xml', data: buildWorksheetXml(entriesToTableRows(workbook?.entries || [])) },
    { name: 'xl/worksheets/sheet2.xml', data: buildWorksheetXml(tagsToTableRows(workbook?.tags || [])) },
    { name: 'xl/worksheets/sheet3.xml', data: buildWorksheetXml(metaToTableRows(workbook?.meta)) },
  ]);
}

function parseSharedStringsXml(xmlText) {
  const strings = [];
  const siRegex = /<si\b[^>]*>([\s\S]*?)<\/si>/g;
  let siMatch;
  while ((siMatch = siRegex.exec(xmlText)) !== null) {
    const inner = siMatch[1];
    let text = '';
    const tRegex = /<t\b[^>]*>([\s\S]*?)<\/t>/g;
    let tMatch;
    while ((tMatch = tRegex.exec(inner)) !== null) {
      text += unescapeXml(tMatch[1]);
    }
    strings.push(text);
  }
  return strings;
}

function parseWorksheetXml(xmlText, sharedStrings) {
  const rows = [];
  const rowRegex = /<row\b[^>]*>([\s\S]*?)<\/row>/g;
  let rowMatch;
  while ((rowMatch = rowRegex.exec(xmlText)) !== null) {
    const rowContent = rowMatch[1];
    const row = [];
    const cellRegex = /<c\b([^>]*)>([\s\S]*?)<\/c>/g;
    let cellMatch;
    while ((cellMatch = cellRegex.exec(rowContent)) !== null) {
      const attrs = cellMatch[1];
      const body = cellMatch[2];
      const refMatch = attrs.match(/\br="([^"]+)"/);
      const typeMatch = attrs.match(/\bt="([^"]+)"/);
      const colIdx = refMatch ? cellRefToColumnIndex(refMatch[1]) : row.length;
      const cellType = typeMatch ? typeMatch[1] : '';

      let value = '';
      if (cellType === 'inlineStr') {
        const tRegex = /<t\b[^>]*>([\s\S]*?)<\/t>/g;
        let tMatch;
        while ((tMatch = tRegex.exec(body)) !== null) {
          value += unescapeXml(tMatch[1]);
        }
      } else {
        const vMatch = body.match(/<v\b[^>]*>([\s\S]*?)<\/v>/);
        const rawVal = vMatch ? unescapeXml(vMatch[1]) : '';
        if (cellType === 's') {
          const idx = parseInt(rawVal, 10);
          value = Number.isFinite(idx) && sharedStrings[idx] !== undefined ? sharedStrings[idx] : '';
        } else if (cellType === 'b') {
          value = rawVal === '1' ? 'true' : 'false';
        } else {
          value = rawVal;
        }
      }

      while (row.length < colIdx) row.push('');
      row[colIdx] = value;
    }
    rows.push(row);
  }
  return rows;
}

/**
 * Decode an OOXML `.xlsx` file into a ThreadLog `BackupWorkbook`.
 * @param {Uint8Array|ArrayBuffer} input
 * @returns {Promise<Object>}
 */
export async function decodeXlsxWorkbook(input) {
  const files = await readZipEntries(input);
  const decoder = new TextDecoder('utf-8');

  const sharedStringsBytes = files.get('xl/sharedStrings.xml');
  const sharedStrings = sharedStringsBytes
    ? parseSharedStringsXml(decoder.decode(sharedStringsBytes))
    : [];

  const relsById = new Map();
  const relsBytes = files.get('xl/_rels/workbook.xml.rels');
  if (relsBytes) {
    const relsXml = decoder.decode(relsBytes);
    const relRegex = /<Relationship\b([^>]*)\/?>/g;
    let m;
    while ((m = relRegex.exec(relsXml)) !== null) {
      const attrs = m[1];
      const id = attrs.match(/\bId="([^"]+)"/)?.[1];
      const target = attrs.match(/\bTarget="([^"]+)"/)?.[1];
      if (id && target) {
        const cleanTarget = target.replace(/^\/+/, '');
        relsById.set(id, cleanTarget.startsWith('xl/') ? cleanTarget : `xl/${cleanTarget}`);
      }
    }
  }

  const sheetPathByName = new Map();
  const wbBytes = files.get('xl/workbook.xml');
  if (wbBytes) {
    const wbXml = decoder.decode(wbBytes);
    const sheetRegex = /<sheet\b([^>]*)\/?>/g;
    let m;
    while ((m = sheetRegex.exec(wbXml)) !== null) {
      const attrs = m[1];
      const name = unescapeXml(attrs.match(/\bname="([^"]+)"/)?.[1] || '');
      const rId = attrs.match(/\br:id="([^"]+)"/)?.[1];
      if (name && rId && relsById.has(rId)) {
        sheetPathByName.set(name.toLowerCase(), relsById.get(rId));
      }
    }
  }

  const readSheet = (tabName, fallbackPath) => {
    const path = sheetPathByName.get(tabName.toLowerCase()) || fallbackPath;
    const sheetBytes = files.get(path);
    if (!sheetBytes) return [];
    return parseWorksheetXml(decoder.decode(sheetBytes), sharedStrings);
  };

  return tableRowsToWorkbook({
    entryRows: readSheet(TAB_ENTRIES, 'xl/worksheets/sheet1.xml'),
    tagRows: readSheet(TAB_TAG_TREE, 'xl/worksheets/sheet2.xml'),
    metaRows: readSheet(TAB_SYNC_META, 'xl/worksheets/sheet3.xml'),
  });
}
