# Collaborative editor backend

The default server is http://localhost:8080. GET /test.html serves the temporary client.
Connect with SockJS at /ws and run STOMP over that connection. All document requests
use STOMP. There are no REST file endpoints. Send JSON with `content-type: application/json`
except for the empty users request.

## Create, join and open

1. Subscribe to `/user/queue/files`, `/user/queue/join` and `/user/queue/errors`
   on the same connection. Replies are private to this session.
2. To create a document before joining, SEND `{"action":"create","name":"Notes"}`
   to `/app/files`. Save the returned codes privately. Creation does not join.
   For an existing document, start with a code from an editor.
3. SEND `{"code":"<code>","userId":"Mona"}` to `/app/join`. The join queue returns
   `{"status":"SUCCESS","documentId":"<id>","role":"EDITOR"}` or the same shape
   with VIEWER. A username is a display label of 1–80 characters. Authorization
   uses the connection and code. Use a new connection to switch documents.
4. Replace `<id>` with the returned ID. Subscribe to the document topics below
   before sending open. Buffer operations while waiting for the snapshot.
   Request users after subscribing.

## File requests

SEND to `/app/files`. Read the corresponding action on `/user/queue/files`.
Names must contain 1–150 characters after trimming. Names and labels exclude control characters.

| Request | Success response |
| --- | --- |
| `{"action":"create","name":"Notes"}` | `{"action":"create","documentId":"<id>","codes":{"editorCode":"<editor>","viewerCode":"<viewer>"}}` |
| `{"action":"list"}` | `{"action":"list","documents":[{"documentId":"<id>","name":"Notes"}]}` or an empty array before joining |
| `{"action":"open","documentId":"<id>"}` | Snapshot below |
| `{"action":"state","documentId":"<id>"}` | Same snapshot with action state |
| `{"action":"codes","documentId":"<id>"}` | Same shape as create with action codes |
| `{"action":"rename","documentId":"<id>","name":"Draft"}` | `{"action":"rename","documentId":"<id>"}` |
| `{"action":"save","documentId":"<id>"}` | `{"action":"save","documentId":"<id>"}` |
| `{"action":"delete","documentId":"<id>"}` | `{"action":"delete","documentId":"<id>"}` |

```json
{
  "action": "open",
  "document": {
    "documentId": "<id>",
    "name": "Notes",
    "state": null,
    "revision": 0,
    "createdAt": "2026-12-14T10:00:00Z",
    "modifiedAt": "2026-12-14T10:00:00Z"
  }
}
```

Both roles can list, open and read their joined document. Only editors can retrieve
codes, rename, save or delete it. Save writes the server snapshot and updates
modifiedAt. Client snapshots are never accepted. Deletion removes both codes and
all memberships. Discard the local document on deletion.

## Document messages

Use SEND prefix `/app/document/<id>/` and SUBSCRIBE prefix `/topic/document/<id>/`.
Both roles can subscribe. The server supplies the sender label from the session.

| Suffix | SEND | Topic payload |
| --- | --- | --- |
| users | Empty body, either role | `["Mona - EDITOR","Ali - VIEWER"]` on request, join or disconnect |
| cursor | Editor, `{"position":4}` (integer 0–2147483647) | `{"userId":"Mona","position":4}` |
| edit | Editor, `{"text":"hello"}` | `{"userId":"Mona","text":"hello"}` for temporary testing only, never persisted |
| operation | Editor, reserved for the team's JSON operation object | Disabled until CRDT integration |
| deleted | No client SEND | `{"documentId":"<id>"}` |

## CRDT integration status

The CRDT package is empty. Operation requests currently return a private error.
New snapshots have null state until the team supplies a Spring implementation of
`com.apt.server.CrdtAdapter`. Its serialized string must preserve block and character
IDs, ordering, tombstones, formatting and any metadata needed for duplicate and
causal handling. Null stored state represents an uninitialized document.
The team must supply validation and semantics for inserts, deletes, replacements,
split, merge, move, copy/paste, bold, italic and undo/redo. No operation schema
is available yet.

The adapter hook commits each accepted snapshot before publishing an envelope
with numeric `revision`, session label `userId` and canonical JSON `operation`.
Discard buffered revisions at or below the snapshot revision. Apply consecutive
newer revisions in order. Request state again on a gap or uncertain delivery.
Revision counts accepted operations only. The temporary client requests a fresh
snapshot on each operation. There is no replay or automatic reconnection.

## Errors and storage

Invalid codes, usernames and repeat joins return an error on the join queue.
Other handler errors use the errors queue, for example
`{"status":"ERROR","message":"Editor access required"}`.
The interceptor silently drops unlisted destinations, direct broker publishing
and unrelated document subscriptions. After a database or delivery error, read
state again before retrying a write.

SQLite uses `editor.db` in the server working directory by default. Set Spring
property `editor.database.path` to a stable file path in an existing writable directory.
Keep the database private because it contains bearer codes. Use one server instance.
Codes survive restarts. Membership ends at disconnect. A permanent personal file
list or owner-only permissions require authenticated accounts and a persistent
account-to-document permission table. Retain an editor code to regain editor access.
