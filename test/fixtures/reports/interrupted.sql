INSERT INTO ai_reports(report_id,owner_id,request_id,query,filter_hash,status,locale,
    provider,model,prompt_version,template_version)
SELECT :'report_id'::uuid,user_id,:'report_id'::uuid,
    jsonb_build_object('requestId',:'report_id','weekStart','2026-02-02','libraryId',NULL,'floor',NULL,'area',NULL),
    'contract-restart','GENERATING','en-US','deepseek','deepseek-flash','weekly-select-v2','weekly-online-v2'
FROM users WHERE user_no='A000001';
