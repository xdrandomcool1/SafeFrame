CREATE TABLE "dispatcher_incidents" (
	"id" text PRIMARY KEY NOT NULL,
	"family_id" text NOT NULL,
	"child_name" text NOT NULL,
	"lat" double precision NOT NULL,
	"lon" double precision NOT NULL,
	"accuracy" double precision,
	"severity" text DEFAULT 'HIGH' NOT NULL,
	"status" text DEFAULT 'active' NOT NULL,
	"created_at" bigint NOT NULL,
	"updated_at" bigint NOT NULL
);
--> statement-breakpoint
CREATE INDEX "dispatcher_incidents_status" ON "dispatcher_incidents" ("status");--> statement-breakpoint
CREATE INDEX "dispatcher_incidents_family" ON "dispatcher_incidents" ("family_id");--> statement-breakpoint
CREATE TABLE "witness_reports" (
	"id" text PRIMARY KEY NOT NULL,
	"incident_id" text,
	"lat" double precision NOT NULL,
	"lon" double precision NOT NULL,
	"description" text,
	"photo_path" text NOT NULL,
	"photo_mime" text NOT NULL,
	"created_at" bigint NOT NULL
);
--> statement-breakpoint
CREATE INDEX "witness_reports_incident" ON "witness_reports" ("incident_id");--> statement-breakpoint
CREATE TABLE "dispatcher_chat" (
	"id" text PRIMARY KEY NOT NULL,
	"incident_id" text,
	"report_id" text,
	"sender_type" text NOT NULL,
	"sender_name" text NOT NULL,
	"message" text NOT NULL,
	"created_at" bigint NOT NULL
);
--> statement-breakpoint
CREATE INDEX "dispatcher_chat_incident" ON "dispatcher_chat" ("incident_id");--> statement-breakpoint
CREATE INDEX "dispatcher_chat_report" ON "dispatcher_chat" ("report_id");--> statement-breakpoint
CREATE TABLE "dispatched_units" (
	"id" text PRIMARY KEY NOT NULL,
	"incident_id" text NOT NULL,
	"unit_type" text NOT NULL,
	"unit_count" integer DEFAULT 1 NOT NULL,
	"status" text DEFAULT 'dispatched' NOT NULL,
	"lat" double precision,
	"lon" double precision,
	"created_at" bigint NOT NULL,
	"updated_at" bigint NOT NULL
);
--> statement-breakpoint
CREATE INDEX "dispatched_units_incident" ON "dispatched_units" ("incident_id");--> statement-breakpoint
CREATE INDEX "dispatched_units_status" ON "dispatched_units" ("status");--> statement-breakpoint
ALTER TABLE "witness_reports" ADD CONSTRAINT "witness_reports_incident_id_dispatcher_incidents_id_fk" FOREIGN KEY ("incident_id") REFERENCES "public"."dispatcher_incidents"("id") ON DELETE set null ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "dispatcher_chat" ADD CONSTRAINT "dispatcher_chat_incident_id_dispatcher_incidents_id_fk" FOREIGN KEY ("incident_id") REFERENCES "public"."dispatcher_incidents"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "dispatcher_chat" ADD CONSTRAINT "dispatcher_chat_report_id_witness_reports_id_fk" FOREIGN KEY ("report_id") REFERENCES "public"."witness_reports"("id") ON DELETE cascade ON UPDATE no action;--> statement-breakpoint
ALTER TABLE "dispatched_units" ADD CONSTRAINT "dispatched_units_incident_id_dispatcher_incidents_id_fk" FOREIGN KEY ("incident_id") REFERENCES "public"."dispatcher_incidents"("id") ON DELETE cascade ON UPDATE no action;
