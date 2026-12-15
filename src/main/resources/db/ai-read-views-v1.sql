-- Apply with the schema-owner account after Hibernate has created the tables.
-- Grant the Agent account SELECT on these views only.
CREATE OR REPLACE SQL SECURITY DEFINER VIEW ai_notice_versions_v1 AS
SELECT v.id AS notice_version_id,
       n.notice_number,
       v.version_number,
       v.official_revision,
       v.title,
       v.published_at,
       v.bid_deadline_at,
       v.document_ref AS body_storage_key,
       v.source_url AS body_source_url
FROM notice_versions v
JOIN notices n ON n.id = v.notice_id;

CREATE OR REPLACE SQL SECURITY DEFINER VIEW ai_notice_attachments_v1 AS
SELECT a.notice_version_id,
       a.id AS attachment_id,
       a.file_name,
       a.storage_key,
       a.content_sha256,
       a.source_url
FROM notice_attachments a;

CREATE OR REPLACE SQL SECURITY DEFINER VIEW ai_checklists_v1 AS
SELECT c.id AS checklist_id,
       c.notice_version_id,
       c.status
FROM checklists c;

CREATE OR REPLACE SQL SECURITY DEFINER VIEW ai_checklist_items_v1 AS
SELECT i.checklist_id,
       i.id AS checklist_item_id,
       i.title,
       i.applicability,
       i.required_documents,
       i.criteria,
       i.due_at,
       i.submission_method,
       i.evidence,
       i.position,
       i.previous_item_id
FROM checklist_items i;

CREATE OR REPLACE SQL SECURITY DEFINER VIEW ai_reviews_v1 AS
SELECT r.id AS review_id,
       r.checklist_id
FROM reviews r
JOIN tracked_notices t ON t.id = r.tracked_notice_id
JOIN checklists c ON c.id = r.checklist_id
JOIN notice_versions v ON v.id = c.notice_version_id AND v.notice_id = t.notice_id;

CREATE OR REPLACE SQL SECURITY DEFINER VIEW ai_review_documents_v1 AS
SELECT rd.review_id,
       rd.document_id,
       d.file_name,
       d.storage_key
FROM review_documents rd
JOIN ai_reviews_v1 valid_review ON valid_review.review_id = rd.review_id
JOIN reviews r ON r.id = rd.review_id
-- Keep the pin with null file fields when it is out of scope, so the Agent fails the entire review.
LEFT JOIN documents d ON d.id = rd.document_id AND d.tracked_notice_id = r.tracked_notice_id;
