-- Local demo contact. The placeholder number is excluded from WhatsApp delivery.
INSERT INTO officers (name, pass_name, employee_id, department, mobile_number, has_pa)
SELECT 'C. Vamsi Krishna IPS', 'C. Vamsi Krishna IPS', 'DEMO-COMMISSIONER',
       'Commissioner of Police South, Bengaluru City', '+910000000000', false
WHERE NOT EXISTS (
    SELECT 1 FROM officers WHERE name = 'C. Vamsi Krishna IPS'
)
ON CONFLICT (employee_id) DO NOTHING;
