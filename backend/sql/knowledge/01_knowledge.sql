CREATE EXTENSION IF NOT EXISTS vector;
CREATE EXTENSION IF NOT EXISTS hstore;
CREATE EXTENSION IF NOT EXISTS "uuid-ossp";

CREATE TABLE kb_generations (
  id uuid PRIMARY KEY, fingerprint text NOT NULL, manifest_hash text NOT NULL,
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE TABLE kb_state (id integer PRIMARY KEY CHECK (id=1), active_id uuid REFERENCES kb_generations(id));
INSERT INTO kb_state(id) VALUES(1);
CREATE TABLE kb_sections (
  generation uuid REFERENCES kb_generations(id), source_id text NOT NULL, section_id text NOT NULL,
  title text NOT NULL, heading text NOT NULL, version text NOT NULL, audience text NOT NULL CHECK(audience IN ('USER','ADMIN')),
  body text NOT NULL, PRIMARY KEY(generation,source_id,section_id)
);
CREATE TABLE kb_vectors (
  id uuid PRIMARY KEY DEFAULT uuid_generate_v4(), content text NOT NULL, metadata jsonb NOT NULL,
  embedding vector(1024) NOT NULL
);
CREATE INDEX ON kb_vectors USING hnsw (embedding vector_cosine_ops);
CREATE INDEX ON kb_vectors ((metadata->>'generation'));
