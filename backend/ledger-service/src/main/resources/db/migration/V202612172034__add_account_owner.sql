-- The customer id comes from the identity provider: no foreign key, because no table here holds customers.
ALTER TABLE account ADD COLUMN owner_id uuid NOT NULL;
