-- Dispatcher bridge (demo, docs/DISPATCHER_BRIDGE.md, PAIRING_PROTOCOL.md §11a).
-- The encrypted family bridge's identity, invites and bridged families. ADD-ONLY.
CREATE TABLE "dispatcher_bridge_identity" (
	"id" text PRIMARY KEY NOT NULL,
	"sealed" text NOT NULL,
	"created_at" bigint NOT NULL
);
--> statement-breakpoint
CREATE TABLE "dispatcher_bridge_invites" (
	"id" text PRIMARY KEY NOT NULL,
	"secret_hash" text NOT NULL,
	"expires_at" bigint NOT NULL,
	"used_at" bigint,
	"created_at" bigint NOT NULL
);
--> statement-breakpoint
CREATE INDEX "dispatcher_bridge_invites_expires" ON "dispatcher_bridge_invites" ("expires_at");--> statement-breakpoint
CREATE TABLE "dispatcher_bridge_families" (
	"family_id" text PRIMARY KEY NOT NULL,
	"child_name" text NOT NULL,
	"parent_device_id" text NOT NULL,
	"sealed_family_key" text,
	"cursor" bigint DEFAULT 0 NOT NULL,
	"joined_at" bigint NOT NULL,
	"last_seen_at" bigint,
	"state" text DEFAULT 'active' NOT NULL
);
