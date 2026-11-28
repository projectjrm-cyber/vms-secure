-- Ensure the user is marked as active
INSERT INTO users (username, password, role, active)
SELECT 'admin', 'dcp001@ECITY', 'ADMIN', true
WHERE NOT EXISTS (SELECT 1 FROM users WHERE username = 'admin');