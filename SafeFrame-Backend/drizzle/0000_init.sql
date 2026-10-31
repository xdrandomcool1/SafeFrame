CREATE TABLE "devices" (
	"id" text PRIMARY KEY NOT NULL,
	"ed25519_public" text NOT NULL,
	"x25519_public" text NOT NULL,
	"platform" text NOT NULL,
	"push_token" text,
	"created_at" bigint NOT NULL
);
--> statement-breakpoint
CREATE TABLE "families" (
	"id" text PRIMARY KEY NOT NULL,
	"created_at" bigint NOT NULL
);
--> statement-breakpoint
CREATE TABLE "members" (
	"family_id" text NOT NULL,
	"device_id" text NOT NULL,
	"role" text NOT NULL,
	"ack_cursor" bigint DEFAULT 0 NOT NULL,
	"joined_at" bigint NOT NULL,
	CONSTRAINT "members_family_id_device_id_pk" PRIMARY KEY("family_id","device_id")
);
--> statement-breakpoint
CREATE TABLE "messages" (
	"cursor" bigserial PRIMARY KEY NOT NULL,
	"id" text NOT NULL,
	"family_id" text NOT NULL,
	"sender" text NOT NULL,
	"envelope" text NOT NULL,
	"expires_at" bigint NOT NULL,
	CONSTRAINT "messages_id_unique" UNIQUE("id")
);
--> statement-breakpoint
CREATE TABLE "nonces" (
	"device_id" text NOT NULL,
	"nonce" text NOT NULL,
	"expires_at" bigint NOT NULL,
	CONSTRAINT "nonces_device_id_nonce_pk" PRIMARY KEY("device_id","nonce")
);
--> statement-breakpoint
CREATE TABLE "pairings" (
	"sid" text PRIMARY KEY NOT NULL,
	"code_hash" text NOT NULL,
	"child_device_id" text NOT NULL,
	"child_family_id" text,
	"parent_device_id" text,
	"family_id" text,
	"wrapped_key_from_parent" text,
	"wrapped_key_from_child" text,
	"attempts" integer DEFAULT 0 NOT NULL,
	"status" text NOT NULL,
	"expires_at" bigint NOT NULL
);
--> statement-breakpoint
ALTER TABLE "members" ADD CONSTRAINT "members_family_id_families_id_fk" FOREIGN KEY ("family_id") REFERENCES "public"."families"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "members" ADD CONSTRAINT "members_device_id_devices_id_fk" FOREIGN KEY ("device_id") REFERENCES "public"."devices"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "messages" ADD CONSTRAINT "messages_family_id_families_id_fk" FOREIGN KEY ("family_id") REFERENCES "public"."families"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "pairings" ADD CONSTRAINT "pairings_child_device_id_devices_id_fk" FOREIGN KEY ("child_device_id") REFERENCES "public"."devices"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "pairings" ADD CONSTRAINT "pairings_parent_device_id_devices_id_fk" FOREIGN KEY ("parent_device_id") REFERENCES "public"."devices"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
CREATE INDEX "members_device" ON "members" USING btree ("device_id");--> statement-breakpoint
CREATE INDEX "messages_family_cursor" ON "messages" USING btree ("family_id","cursor");--> statement-breakpoint
CREATE INDEX "messages_expires" ON "messages" USING btree ("expires_at");--> statement-breakpoint
CREATE INDEX "nonces_expires" ON "nonces" USING btree ("expires_at");--> statement-breakpoint
CREATE INDEX "pairings_expires" ON "pairings" USING btree ("expires_at");