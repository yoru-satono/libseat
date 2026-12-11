using System.Text.Json;
using Npgsql;

namespace LibSeat.Api;

internal sealed class AiReportStore(NpgsqlDataSource database)
{
    private const string Fields = """
        report_id, query, status, provider, model, prompt_version, template_version,
        input_tokens, output_tokens, usage_known, duration_ms, failure_code, failure_message, created_at, completed_at, locale
        """;
    private const string Full = Fields + ", document, selection";

    internal async Task<NpgsqlConnection> OpenAsync(CancellationToken ct) => await database.OpenConnectionAsync(ct);

    internal async Task LockAdminAsync(NpgsqlTransaction transaction, Guid owner, DateTimeOffset now, CancellationToken ct)
    {
        await using var command = Command(transaction, """
            SELECT role::text,status::text,locked_until FROM users WHERE user_id=$1 FOR UPDATE
            """, owner);
        await using var reader = await command.ExecuteReaderAsync(ct);
        if (!await reader.ReadAsync(ct)) throw new AnalyticsFailure("A0410", null);
        var error = AuthAccount.LoginError(reader.GetString(1),
            reader.IsDBNull(2) ? null : reader.GetFieldValue<DateTimeOffset>(2), now);
        if (error is not null) throw new AnalyticsFailure(error, null);
        if (reader.GetString(0) != "ADMIN") throw new AnalyticsFailure("A0301", null);
    }

    internal async Task<AiReportView?> FindRequestAsync(NpgsqlTransaction transaction, Guid owner, Guid request, CancellationToken ct)
    {
        await using var command = Command(transaction, $"SELECT {Full} FROM ai_reports WHERE owner_id=$1 AND request_id=$2", owner, request);
        return (await ReadAsync(command, ct)).SingleOrDefault();
    }

    internal async Task<AiReportView> InsertAsync(NpgsqlTransaction transaction, Guid owner, Guid id,
        AiReportQuery query, AiSettings settings, string locale, CancellationToken ct)
    {
        var json = JsonSerializer.Serialize(query, AiText.Wire);
        await using var command = Command(transaction, $"""
            INSERT INTO ai_reports(report_id,owner_id,request_id,query,filter_hash,status,provider,model,prompt_version,template_version,locale)
            VALUES ($1,$2,$3,$4::jsonb,$5,'GENERATING',$6,$7,$8,$9,$10) RETURNING {Full}
            """, id, owner, query.RequestId, json, AiReportContent.Hash(json), settings.Provider, settings.Model,
            AiReportContent.Prompt, AiReportContent.Template, locale);
        return (await ReadAsync(command, ct)).Single();
    }

    internal async Task<AiReportView> GetAsync(Guid owner, Guid id, CancellationToken ct)
    {
        await using var command = Create($"SELECT {Full} FROM ai_reports WHERE owner_id=$1 AND report_id=$2", owner, id);
        return (await ReadAsync(command, ct)).SingleOrDefault() ?? throw new AiFailure("A0410", "error.A0410");
    }

    internal async Task<PageResult<AiReportView>> ListAsync(Guid owner, int page, int pageSize, CancellationToken ct)
    {
        await using var connection = await OpenAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(System.Data.IsolationLevel.RepeatableRead, ct);
        await using var count = Command(transaction, "SELECT count(*) FROM ai_reports WHERE owner_id=$1", owner);
        var total = (long)(await count.ExecuteScalarAsync(ct))!;
        await using var command = Command(transaction, $"""
            SELECT {Fields}, null::jsonb AS document, null::jsonb AS selection
            FROM ai_reports WHERE owner_id=$1 ORDER BY created_at DESC,report_id LIMIT $2 OFFSET $3
            """, owner, pageSize, (long)(page - 1) * pageSize);
        var rows = await ReadAsync(command, ct);
        await transaction.CommitAsync(ct);
        return new(rows, total, page, pageSize, (int)((total + pageSize - 1) / pageSize));
    }

    internal async Task DeleteAsync(Guid owner, Guid id, CancellationToken ct)
    {
        await using var command = Create("DELETE FROM ai_reports WHERE owner_id=$1 AND report_id=$2 AND status<>'GENERATING'", owner, id);
        if (await command.ExecuteNonQueryAsync(ct) == 1) return;
        await GetAsync(owner, id, ct);
        throw new AiFailure("A0400", "aiReportService.message13");
    }

    internal async Task SaveDocumentAsync(Guid id, AiReportDocument document, CancellationToken ct)
    {
        await using var command = Create("""
            UPDATE ai_reports SET document=$2::jsonb WHERE report_id=$1 AND status='GENERATING'
            """, id, JsonSerializer.Serialize(document, AiText.Wire));
        if (await command.ExecuteNonQueryAsync(ct) != 1) throw new InvalidOperationException("Report is no longer generating.");
    }

    internal async Task CompleteAsync(Guid id, Guid owner, AiReportSelection selection, AiUsage usage, long elapsed,
        TimeProvider clock, CancellationToken ct)
    {
        await using var connection = await OpenAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(ct);
        await LockAdminAsync(transaction, owner, clock.GetUtcNow(), ct);
        await using var command = Command(transaction, """
            UPDATE ai_reports SET status='READY',selection=$2::jsonb,input_tokens=$3,output_tokens=$4,
                usage_known=$5,duration_ms=$6,completed_at=now() WHERE report_id=$1 AND status='GENERATING'
            """, id, JsonSerializer.Serialize(selection, AiText.Wire), usage.Input, usage.Output, usage.Input > 0 || usage.Output > 0, elapsed);
        if (await command.ExecuteNonQueryAsync(ct) != 1) throw new InvalidOperationException("Report is no longer generating.");
        await transaction.CommitAsync(ct);
    }

    internal async Task FailAsync(Guid id, string code, string message, long elapsed, CancellationToken ct)
    {
        await using var command = Create("""
            UPDATE ai_reports SET status='FAILED',failure_code=$2,failure_message=$3,duration_ms=$4,completed_at=now()
            WHERE report_id=$1 AND status='GENERATING'
            """, id, code, message, elapsed);
        await command.ExecuteNonQueryAsync(ct);
    }

    internal async Task RecoverAsync(CancellationToken ct)
    {
        await using var command = Create("""
            UPDATE ai_reports SET status='FAILED',failure_code='INTERRUPTED',completed_at=now(),
                failure_message=CASE locale WHEN 'en-US' THEN $1 ELSE $2 END WHERE status='GENERATING'
            """, AiText.Message(true, "aiReportService.interrupted"), AiText.Message(false, "aiReportService.interrupted"));
        await command.ExecuteNonQueryAsync(ct);
    }

    private static async Task<List<AiReportView>> ReadAsync(NpgsqlCommand command, CancellationToken ct)
    {
        await using var reader = await command.ExecuteReaderAsync(ct);
        var result = new List<AiReportView>();
        while (await reader.ReadAsync(ct))
        {
            var query = JsonSerializer.Deserialize<AiReportQuery>(reader.GetString(1), AiText.Wire)!;
            var template = reader.GetString(6);
            var prompt = reader.GetString(5);
            var english = reader.GetString(15) == "en-US";
            AiReportDocument? document = null;
            AiReportSelection? selection = null;
            if (template == AiReportContent.Template && prompt == AiReportContent.Prompt)
            {
                if (!reader.IsDBNull(16)) document = JsonSerializer.Deserialize<AiReportDocument>(reader.GetString(16), AiText.Wire);
                if (!reader.IsDBNull(17)) selection = JsonSerializer.Deserialize<AiReportSelection>(reader.GetString(17), AiText.Wire);
            }
            result.Add(new(reader.GetGuid(0), query, reader.GetString(2), document, selection,
                reader.GetString(3), reader.GetString(4), prompt, template, reader.GetInt32(7), reader.GetInt32(8), reader.GetBoolean(9),
                reader.GetInt64(10), reader.IsDBNull(11) ? null : reader.GetString(11), reader.IsDBNull(12) ? null : reader.GetString(12),
                reader.GetFieldValue<DateTimeOffset>(13), reader.IsDBNull(14) ? null : reader.GetFieldValue<DateTimeOffset>(14),
                document is null || selection is null ? [] : AiReportContent.Statements(document, selection.SummaryFactIds),
                document is null || selection is null ? [] : AiReportContent.Statements(document, selection.ChangeFactIds),
                selection is null ? [] : AiReportContent.Suggest(selection, english), reader.GetString(15)));
        }
        return result;
    }

    private NpgsqlCommand Create(string sql, params object[] args) => Bind(database.CreateCommand(sql), args);
    private static NpgsqlCommand Command(NpgsqlTransaction transaction, string sql, params object[] args) =>
        Bind(new(sql, transaction.Connection, transaction), args);

    private static NpgsqlCommand Bind(NpgsqlCommand command, object[] args)
    {
        foreach (var value in args) command.Parameters.Add(new NpgsqlParameter { Value = value });
        return command;
    }
}
