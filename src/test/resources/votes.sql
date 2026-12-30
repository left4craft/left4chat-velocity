-- As in left4web/migrations/006_votes.sql.
DROP TABLE IF EXISTS votes, streaks, streak_reminders, discord_users;
CREATE TABLE votes (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  uuid uuid NOT NULL,
  site text NOT NULL,
  day integer NOT NULL,
  voted_at timestamptz NOT NULL,
  told boolean NOT NULL,
  paid_at timestamptz,
  UNIQUE (uuid, site, day)
);
CREATE INDEX votes_unpaid ON votes (uuid) WHERE paid_at IS NULL;
CREATE TABLE streaks (
  uuid uuid PRIMARY KEY,
  name text NOT NULL,
  streak integer NOT NULL, best integer NOT NULL, freezes integer NOT NULL,
  lost integer NOT NULL, lost_until integer NOT NULL,
  day integer NOT NULL,
  sites text[] NOT NULL,
  new_frozen integer NOT NULL, new_lost integer NOT NULL, new_unlocked integer[] NOT NULL,
  until timestamptz NOT NULL
);
CREATE TABLE streak_reminders (
  discord_id bigint PRIMARY KEY,
  state text NOT NULL CHECK (state IN ('off', 'asked', 'on')),
  asked_at timestamptz NOT NULL,
  reminded_for integer
);
-- As the Paper-side Left4Chat makes it.
CREATE TABLE discord_users (
  uuid UUID PRIMARY KEY,
  nick VARCHAR(64),
  discordID BIGINT UNIQUE
);
