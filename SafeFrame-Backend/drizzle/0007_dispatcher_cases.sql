-- Dispatcher cases (relay 1.23.0, docs/PAIRING_PROTOCOL.md §12): the parent's per-child switch, a key
-- per SOS instead of the family key, and one organization handling each case. An SOS without a
-- position must reach the dispatcher too, so lat/lon become nullable.
ALTER TABLE "families" ADD COLUMN "dispatcher_sharing" boolean DEFAULT false NOT NULL;--> statement-breakpoint
ALTER TABLE "dispatcher_incidents" ALTER COLUMN "lat" DROP NOT NULL;--> statement-breakpoint
ALTER TABLE "dispatcher_incidents" ALTER COLUMN "lon" DROP NOT NULL;--> statement-breakpoint
ALTER TABLE "dispatcher_incidents" ADD COLUMN "located_at" bigint;--> statement-breakpoint
ALTER TABLE "dispatcher_incidents" ADD COLUMN "organization" text;--> statement-breakpoint
ALTER TABLE "dispatcher_incidents" ADD COLUMN "taken_at" bigint;--> statement-breakpoint
ALTER TABLE "dispatcher_incidents" ADD COLUMN "close_reason" text;--> statement-breakpoint
ALTER TABLE "dispatcher_incidents" ADD COLUMN "close_note" text;--> statement-breakpoint
ALTER TABLE "dispatcher_incidents" ADD COLUMN "family_ended_at" bigint;--> statement-breakpoint
ALTER TABLE "dispatcher_incidents" ADD COLUMN "created_by" text;--> statement-breakpoint
ALTER TABLE "dispatcher_incidents" ADD COLUMN "sealed_case_key" text;--> statement-breakpoint
CREATE INDEX "dispatcher_incidents_updated" ON "dispatcher_incidents" ("updated_at");
