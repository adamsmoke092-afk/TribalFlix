Room exports the schema JSON for each database version into this directory.

The export is what lets a migration be checked against the schema it was
written for: the JSON records the exact columns, types, nullability and
primary key of every version, so a migration that drifts from the entity is
visible in a diff rather than only at runtime.

The directory is tracked with this file so it exists before the build runs.
