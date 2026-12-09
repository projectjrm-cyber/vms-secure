ALTER TABLE organizational_units ADD COLUMN division_root boolean NOT NULL DEFAULT false;

CREATE FUNCTION reporting_unit_tree(root_id bigint, descendants_only boolean)
RETURNS TABLE(unit_id bigint) LANGUAGE sql STABLE AS $$
    WITH RECURSIVE tree(id) AS (
        SELECT id FROM organizational_units WHERE id = root_id AND active
        UNION
        SELECT child.id FROM organizational_units child JOIN tree ON child.parent_id = tree.id WHERE child.active
    )
    SELECT id FROM tree WHERE NOT descendants_only OR id <> root_id
$$;
REVOKE EXECUTE ON FUNCTION reporting_unit_tree(bigint, boolean) FROM PUBLIC;
