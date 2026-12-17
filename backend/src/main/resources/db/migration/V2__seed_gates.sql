INSERT INTO gate (code, terminal)
SELECT t || n::text, t
FROM unnest(ARRAY['A', 'B']) AS t, generate_series(1, 10) AS n;
