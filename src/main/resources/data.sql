INSERT INTO inventory (product_id, stock, version)
VALUES (
    '00000000-0000-0000-0000-000000000001',
    100,
    0
)
ON CONFLICT (product_id) DO NOTHING;