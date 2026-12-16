# Event membership check

Public endpoint, available in every environment:

```text
GET https://p01--baddie-bot--tjjwsp2l8xzp.code.run/api/event/members/exists?username=example
```

No Authorization or X-Event-Key header is required. A successful response is a JSON boolean (`true` or `false`). Pass Discord `user.username`, not the guild nickname or global display name. Matching is exact and case-sensitive. Blank or oversized input returns HTTP 400; Discord/configuration failures return 502/503, not `false`.

The bot loads all guild members, including every page and members with no selected roles. It caches an immutable `List<String>` containing their usernames in process memory for 10 minutes from completion of the successful load. First use after expiry refreshes the list. Concurrent requests share a single refresh. Restarting the bot clears the cache; each bot instance has its own cache. Membership and username changes can take up to 10 minutes to appear. A failed refresh never publishes an incomplete cache.

Hosting must configure `service.discord.guildId` and `service.discord.token`. The application imports `envs/${APP_ENV:local}.properties` when available. Discord must allow listing guild members (Server Members Intent).

This replaces the previous `/api/event/members/{userId}` endpoint and its X-Event-Key contract. The separate local-only `/api/discord/members` endpoint keeps its existing role-filtered behavior.

For the Halloween site, set `DISCORDBOT_URL` to the hosting base URL above and change its membership request to `/api/event/members/exists?username=...`. Expect a boolean response. During OAuth, use the username supplied by Discord's `/users/@me` response, rather than trusting a username typed by a visitor. The site must still authenticate the visitor through Discord before saving a participant.

The endpoint supports server-to-server calls. Browser cross-origin access is not enabled; use the site's backend for the OAuth membership check.

`GET /api/event/members/partner?exclude=<viewer-Discord-ID>` returns one random human guild member as `{"id":"…","displayName":"…"}`. Authenticate with `X-Event-Notification-Key`. The roster uses the same membership cache and excludes the requesting account and bots.

## Full guild roster

Send a server-to-server request with the existing event key:

```http
GET /api/event/members
X-Event-Notification-Key: <EVENT_NOTIFICATION_KEY>
```

The response is a JSON array. Each entry includes the Discord ID as a string, the Discord username, the display name on the server, and the avatar URL:

```json
[
  {
    "id": "123456789012345679",
    "username": "luckerfourleaf",
    "displayName": "это sunny",
    "avatarUrl": "https://cdn.discordapp.com/embed/avatars/0.png"
  }
]
```

The roster includes every Discord guild member, including bots and members without selected roles. It shares the in-process 10-minute cache with the other event membership endpoints. Missing or invalid keys return HTTP 401.

## Member profile and avatar

```text
GET /api/event/members/profile?username=luckerfourleaf
```

Uses the same exact Discord username lookup and shared 10-minute cache as `/exists`. The response adds `avatarUrl` without changing existing fields:

```json
{
  "member": true,
  "displayName": "это sunny",
  "roles": ["998350106023698432"],
  "joined_at": "2020-06-01T00:00:00Z",
  "avatarUrl": "https://cdn.discordapp.com/avatars/123456789012345679/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa.png?size=512"
}
```

Avatar priority: guild-specific avatar, global user avatar, then Discord's default avatar. Custom avatars request size 512; animated hashes use animated WebP. Default avatar images have a fixed resolution even when a size is requested. URL construction follows [Discord's image formatting reference](https://github.com/discord/discord-api-docs/blob/main/developers/reference.mdx#image-formatting).

For an unknown username, `member` is `false`, `displayName`, `joined_at` and `avatarUrl` are `null`, and `roles` is empty. Avatar changes follow the shared cache lifetime; restarting the bot clears that cache. Deploy/restart the updated bot for the new field to appear in the hosted API. The BADDIE website already reads `avatarUrl`.

## Local Discord tier list

Start the bot with the existing Discord token and guild configuration:

```powershell
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.arguments=--service.tier-list.enabled=true --server.address=127.0.0.1"
```

Open [the tier list](http://127.0.0.1:8080/tier-list). Use an available port if another app already uses 8080. The page and its roster endpoint are disabled by default. Enable them only on a local or access-controlled instance, since everyone who can access that instance can read the roster.

The first successful request saves the full roster to `data/tier-list/members.json`. Later requests read this snapshot, including after a server restart. Set `service.tier-list.roster-file` to use a different file on persistent storage. To import the current Discord roster again, stop the app, remove the snapshot, and restart.

Tiers, placements, and removals are saved in the current browser. Removing a card excludes it from the tier list after refresh without changing server membership.

## Event notifications

The notification endpoints return HTTP 204 on success and require server-side keys. Keep those keys out of browser code and Git.

| Endpoint | Header | JSON |
| --- | --- | --- |
| `POST /api/event/notifications/announcement` | `X-Event-Announcement-Key` | `{"text":"Новогодний ивент открыт!"}` |
| `POST /api/event/notifications/santa` | `X-Event-Notification-Key` | `{"recipientId":"123456789012345678","message":"Тестовое сообщение"}` |
| `POST /api/event/notifications/mini-event` | `X-Event-Notification-Key` | `{"organizerId":"123456789012345678","title":"Настолки","description":"Встречаемся в голосовом","capacity":8,"start":"19:30","end":"21:00","date":"2026-12-12"}` |

Set `EVENT_ANNOUNCEMENT_KEY` and `EVENT_ANNOUNCEMENT_CHANNEL_ID` on the bot host. The bot posts a single `@here` in the configured guild channel and needs permission to send messages and mention everyone there.

The DM endpoint sends the supplied `message` verbatim, up to 2,000 characters, without triggering mentions. A Discord user who cannot receive the DM produces HTTP 422. The site can supply an optional `Idempotency-Key` header for retries.

The mini-event endpoint posts in channel `1576974282179870895`. Allow the bot to send messages, embed links, and attach files in that channel. The announcement mentions only the organizer. The compact card links to the event board and shows one of the six bundled JPEGs as its thumbnail. Supply the event day as `date` in `YYYY-MM-DD` format. Use null for unlimited capacity and null for both times when the activity spans the day.

For notifications, set the same `EVENT_NOTIFICATION_KEY` in the bot host and Sites secrets. On the bot host set `SANTA_SITE_URL` to the event site's HTTPS origin, `SANTA_SITE_ACCESS_TOKEN` to the Sites service-access token for a private site, and `SANTA_NOTIFICATION_POLL_ENABLED=true`. Keep the Sites service token only on the bot host. The site calls the DM endpoint immediately with the sender role and site link. The bot checks the site every five minutes for delivery retries.
