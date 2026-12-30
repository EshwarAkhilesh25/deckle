create table documents (
  id uuid primary key default gen_random_uuid(),
  title text not null,
  owner_id uuid not null references accounts,
  link_key text unique,
  link_role text check (link_role in ('EDITOR', 'VIEWER')),
  -- The number of the latest change. Its row lock is what puts all changes in one order.
  head_seq bigint not null default 0,
  next_site int not null default 1,
  -- Copies for the library and for searching. They may be a few seconds behind.
  body text not null default '',
  body_seq bigint not null default 0,
  search tsvector generated always as (
    setweight(to_tsvector('simple', title), 'A') || to_tsvector('simple', left(body, 300000))
  ) stored,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  deleted_at timestamptz
);
create index documents_search on documents using gin (search);

create table members (
  document_id uuid not null references documents,
  account_id uuid not null references accounts,
  role text not null check (role in ('OWNER', 'EDITOR', 'VIEWER')),
  primary key (document_id, account_id)
);
create index members_account on members (account_id);

-- One row per browser tab that ever opened the document.
create table sites (
  document_id uuid not null references documents,
  site int not null,
  account_id uuid not null references accounts,
  color int not null,
  -- The last change received from this tab. Anything up to here is a repetition.
  received bigint not null default 0,
  primary key (document_id, site)
);

-- The document itself: every change ever made, in order.
create table changes (
  document_id uuid not null references documents,
  seq bigint not null,
  site int not null,
  n bigint not null,
  ops json not null,
  created_at timestamptz not null default now(),
  primary key (document_id, seq),
  unique (document_id, site, n)
);

-- Full copies, only there to avoid reading all changes from the start.
create table snapshots (
  document_id uuid not null references documents,
  seq bigint not null,
  state json not null,
  primary key (document_id, seq)
);

create table comments (
  id uuid primary key default gen_random_uuid(),
  document_id uuid not null references documents,
  parent_id uuid references comments,
  account_id uuid not null references accounts,
  body text not null,
  -- The first and last character it belongs to. Ids stay valid however the text moves.
  from_counter bigint,
  from_site int,
  to_counter bigint,
  to_site int,
  quote text,
  resolved_at timestamptz,
  created_at timestamptz not null default now(),
  check ((parent_id is null) = (from_counter is not null))
);
create index comments_document on comments (document_id, created_at);
