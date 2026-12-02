ALTER TABLE "pairings" ADD COLUMN "pin_salt" text;--> statement-breakpoint
ALTER TABLE "pairings" ADD COLUMN "pin_iter" integer;--> statement-breakpoint
ALTER TABLE "pairings" ADD COLUMN "pin_verifier" text;--> statement-breakpoint
ALTER TABLE "pairings" ADD COLUMN "pin_attempts" integer DEFAULT 0 NOT NULL;--> statement-breakpoint
ALTER TABLE "pairings" ADD COLUMN "pin_confirm" text;--> statement-breakpoint
CREATE TABLE "pin_locks" (
	"device_id" text PRIMARY KEY NOT NULL,
	"lockouts" integer DEFAULT 0 NOT NULL,
	"locked_until" bigint NOT NULL
);
--> statement-breakpoint
ALTER TABLE "pin_locks" ADD CONSTRAINT "pin_locks_device_id_devices_id_fk" FOREIGN KEY ("device_id") REFERENCES "public"."devices"("id") ON DELETE cascade ON UPDATE no action;
