-- Dispatcher access (relay 1.22.0, docs/DISPATCHER_ACCESS.md): named accounts instead of one shared
-- token, server-side sessions, and an audit log that outlives the account it names. ADD-ONLY.
CREATE TABLE "dispatcher_accounts" (
	"id" text PRIMARY KEY NOT NULL,
	"organization" text NOT NULL,
	"name" text NOT NULL,
	"email" text NOT NULL,
	"password_hash" text,
	"sealed_totp_secret" text NOT NULL,
	"totp_last_step" bigint DEFAULT 0 NOT NULL,
	"setup_hash" text,
	"setup_expires_at" bigint,
	"created_at" bigint NOT NULL,
	"last_login_at" bigint
);
--> statement-breakpoint
CREATE UNIQUE INDEX "dispatcher_accounts_email" ON "dispatcher_accounts" ("email");--> statement-breakpoint
CREATE UNIQUE INDEX "dispatcher_accounts_setup" ON "dispatcher_accounts" ("setup_hash");--> statement-breakpoint
CREATE TABLE "dispatcher_sessions" (
	"token_hash" text PRIMARY KEY NOT NULL,
	"account_id" text NOT NULL,
	"created_at" bigint NOT NULL,
	"expires_at" bigint NOT NULL
);
--> statement-breakpoint
CREATE INDEX "dispatcher_sessions_account" ON "dispatcher_sessions" ("account_id");--> statement-breakpoint
CREATE INDEX "dispatcher_sessions_expires" ON "dispatcher_sessions" ("expires_at");--> statement-breakpoint
CREATE TABLE "dispatcher_audit" (
	"seq" bigserial PRIMARY KEY NOT NULL,
	"at" bigint NOT NULL,
	"account_id" text,
	"actor" text NOT NULL,
	"organization" text NOT NULL,
	"action" text NOT NULL,
	"target" text
);
--> statement-breakpoint
CREATE INDEX "dispatcher_audit_at" ON "dispatcher_audit" ("at");--> statement-breakpoint
ALTER TABLE "dispatcher_sessions" ADD CONSTRAINT "dispatcher_sessions_account_id_dispatcher_accounts_id_fk" FOREIGN KEY ("account_id") REFERENCES "public"."dispatcher_accounts"("id") ON DELETE cascade ON UPDATE no action;
