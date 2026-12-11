using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Npgsql;

namespace LibSeat.Api;

internal sealed class AiActionService(NpgsqlDataSource database, ReservationService reservations, AiSettings settings, TimeProvider clock)
{
    private sealed record Actor(bool Administrator, string? LoginError);
    private sealed record Stored(AiActionView View, bool Administrator);
    private sealed record StoredError(string Code, string Message, string? Reason, IReadOnlyDictionary<string, object>? Details,
        string? TemplateId, string? EnglishMessage, string? ChineseMessage);

    internal Task<AiActionView> PrepareAsync(Guid owner, bool administrator, Guid conversation, Guid request, Guid source,
        AiActionSelection selection, Action verifyConversation, bool english, CancellationToken ct)
    {
        RequireEnabled();
        return WithOwnerAsync(owner, async (transaction, actor) =>
        {
            RequireLogin(actor, english);
            if (actor.Administrator != administrator) throw Reject("aiActionService.message", english);
            verifyConversation();
            var target = await InspectAsync(transaction, owner, selection, preview: true, english, ct);
            var pending = await ReadAsync(transaction, """
                SELECT * FROM ai_actions WHERE owner_id=$1 AND conversation_id=$2 AND status='PENDING' FOR UPDATE
                """, english, ct, owner, conversation);
            if (pending.SingleOrDefault() is { } existing)
            {
                var view = await NormalizeAsync(transaction, actor, existing, english, ct);
                if (view.Status == "PENDING")
                {
                    if (view.Type == selection.Type && view.Target == target)
                    {
                        verifyConversation();
                        return view;
                    }
                    await FinishAsync(transaction, view, "CANCELLED", null, Reject("aiActionService.message2", english), ct);
                }
            }

            var now = clock.GetUtcNow();
            var id = Guid.NewGuid();
            var json = JsonSerializer.Serialize(target, AiText.Wire);
            var hash = Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(json)));
            await using var insert = Command(transaction, """
                INSERT INTO ai_actions(action_id,owner_id,conversation_id,source_request_id,source_result_id,action_type,
                    status,administrator,target,target_hash,created_at,expires_at)
                VALUES ($1,$2,$3,$4,$5,$6,'PENDING',$7,$8::jsonb,$9,$10,$11)
                """, id, owner, conversation, request, source, selection.Type, administrator, json, hash, now, now.AddMinutes(5));
            await insert.ExecuteNonQueryAsync(ct);
            verifyConversation();
            return (await LoadAsync(transaction, owner, id, english, ct)).View;
        }, ct);
    }

    internal Task<AiActionView> ConfirmAsync(Guid owner, Guid id, bool english, CancellationToken ct)
    {
        RequireEnabled();
        return WithOwnerAsync(owner, async (transaction, actor) =>
        {
            RequireLogin(actor, english);
            var view = await NormalizeAsync(transaction, actor, await LoadAsync(transaction, owner, id, english, ct), english, ct);
            if (view.Status != "PENDING") return view;

            const string savepoint = "booking";
            await transaction.SaveAsync(savepoint, ct);
            ReservationResponse result;
            try
            {
                var target = view.Target;
                var selection = new AiActionSelection(view.Type, new(target.Seat.Id, target.Date, target.StartTime, target.EndTime), target.ReservationId);
                if (await InspectAsync(transaction, owner, selection, preview: false, english, ct) != target)
                    throw Reject("aiActionService.message3", english);

                var response = selection.ReservationId is { } reservation
                    ? await reservations.CancelForActionAsync(transaction, owner, reservation, english, ct)
                    : await reservations.CreateAsync(transaction, owner, selection.Slot, english, ct);
                CheckBusiness(response, english);
                result = response.Data ?? throw new InvalidOperationException("Missing reservation receipt.");
            }
            catch (AiActionRejected error) when (!error.Error.Code.StartsWith('C'))
            {
                await transaction.RollbackAsync(savepoint, ct);
                return await FinishAsync(transaction, view, "FAILED", null, error, ct);
            }
            return await FinishAsync(transaction, view, "SUCCEEDED", result, null, ct);
        }, ct);
    }

    internal Task<AiActionView> GetAsync(Guid owner, Guid id, bool dismiss, bool english, CancellationToken ct) =>
        WithOwnerAsync(owner, async (transaction, actor) =>
        {
            var view = await NormalizeAsync(transaction, actor, await LoadAsync(transaction, owner, id, english, ct), english, ct);
            return dismiss && view.Status == "PENDING"
                ? await FinishAsync(transaction, view, "CANCELLED", null, Reject("aiActionService.message4", english), ct)
                : view;
        }, ct);

    internal Task<IReadOnlyList<AiActionView>> HistoryAsync(Guid owner, Guid conversation, bool english, CancellationToken ct) =>
        WithOwnerAsync<IReadOnlyList<AiActionView>>(owner, async (transaction, actor) =>
        {
            var actions = await ReadAsync(transaction, """
                SELECT * FROM ai_actions WHERE owner_id=$1 AND conversation_id=$2 ORDER BY created_at DESC,action_id DESC LIMIT 10
                """, english, ct, owner, conversation);
            var history = new List<AiActionView>();
            foreach (var action in actions.AsEnumerable().Reverse())
                history.Add(await NormalizeAsync(transaction, actor, action, english, ct));
            return history;
        }, ct);

    internal async Task CloseAsync(Guid owner, Guid conversation, bool english, CancellationToken ct, Action? beginClose = null)
    {
        await WithOwnerAsync(owner, async (transaction, _) =>
        {
            beginClose?.Invoke();
            var error = Reject("aiActionService.message5", english);
            await using var command = Command(transaction, """
                UPDATE ai_actions SET status='CANCELLED',completed_at=$3,error=$4::jsonb
                WHERE owner_id=$1 AND conversation_id=$2 AND status='PENDING'
                """, owner, conversation, clock.GetUtcNow(), Encode(error));
            return await command.ExecuteNonQueryAsync(ct);
        }, ct);
    }

    private async Task<AiActionTarget> InspectAsync(NpgsqlTransaction transaction, Guid owner, AiActionSelection selection,
        bool preview, bool english, CancellationToken ct)
    {
        var slot = selection.Slot;
        AiActionSeat seat;
        await using (var command = Command(transaction, """
            SELECT l.library_id,l.name,s.seat_no,s.floor,s.area::text,s.has_power,s.has_computer,s.has_window
            FROM seats s JOIN libraries l ON l.library_id=s.library_id WHERE s.seat_id=$1 FOR UPDATE OF s
            """, slot.SeatId))
        await using (var reader = await command.ExecuteReaderAsync(ct))
        {
            if (!await reader.ReadAsync(ct)) throw Reject("seatService.message5", english, "A0410");
            seat = new(slot.SeatId, reader.GetGuid(0), reader.GetString(1), reader.GetString(2), reader.GetInt16(3),
                reader.GetString(4), reader.GetBoolean(5), reader.GetBoolean(6), reader.GetBoolean(7));
        }

        if (selection.ReservationId is { } reservation)
        {
            var response = await reservations.ReadActionReservationAsync(transaction, owner, reservation, english, ct);
            CheckBusiness(response, english);
            var row = response.Data!;
            if (row.SeatId != slot.SeatId || row.Date != slot.Date || row.StartTime != slot.Start || row.EndTime != slot.End)
                throw Reject("aiActionService.message6", english);
            if (preview && !row.CanCancel)
            {
                var code = row.Status == "ACTIVE" ? "B0301" : "B0300";
                throw Reject("error." + code, english, code);
            }
        }
        else if (preview)
        {
            CheckBusiness(await reservations.CreateAsync(transaction, owner, slot, english, ct, preview: true), english);
        }
        return new(seat, selection.ReservationId, slot.Date, slot.Start, slot.End);
    }

    private async Task<T> WithOwnerAsync<T>(Guid owner, Func<NpgsqlTransaction, Actor, Task<T>> work, CancellationToken ct)
    {
        await using var connection = await database.OpenConnectionAsync(ct);
        await using var transaction = await connection.BeginTransactionAsync(System.Data.IsolationLevel.ReadCommitted, ct);
        Actor actor;
        await using (var command = Command(transaction, "SELECT role::text,status::text,locked_until FROM users WHERE user_id=$1 FOR UPDATE", owner))
        await using (var reader = await command.ExecuteReaderAsync(ct))
        {
            if (!await reader.ReadAsync(ct)) throw new AiFailure("A0410", "error.A0410");
            actor = new(reader.GetString(0) == "ADMIN", AuthAccount.LoginError(reader.GetString(1),
                reader.IsDBNull(2) ? null : reader.GetFieldValue<DateTimeOffset>(2), clock.GetUtcNow()));
        }
        var result = await work(transaction, actor);
        await transaction.CommitAsync(ct);
        return result;
    }

    private static async Task<Stored> LoadAsync(NpgsqlTransaction transaction, Guid owner, Guid id, bool english, CancellationToken ct) =>
        (await ReadAsync(transaction, "SELECT * FROM ai_actions WHERE owner_id=$1 AND action_id=$2 FOR UPDATE", english, ct, owner, id))
            .SingleOrDefault() ?? throw new AiFailure("A0410", "error.A0410");

    private static async Task<List<Stored>> ReadAsync(NpgsqlTransaction transaction, string sql, bool english, CancellationToken ct, params object[] args)
    {
        await using var command = Command(transaction, sql, args);
        await using var reader = await command.ExecuteReaderAsync(ct);
        var rows = new List<Stored>();
        while (await reader.ReadAsync(ct))
        {
            var completed = reader.GetOrdinal("completed_at");
            var result = Json<ReservationResponse>("result");
            var storedError = Json<StoredError>("error");
            var error = storedError is null ? null : new AiActionError(storedError.Code,
                Localized(storedError, english), storedError.Reason, storedError.Details);
            rows.Add(new(new(reader.GetGuid(reader.GetOrdinal("action_id")), reader.GetGuid(reader.GetOrdinal("conversation_id")),
                reader.GetString(reader.GetOrdinal("action_type")), reader.GetString(reader.GetOrdinal("status")), Json<AiActionTarget>("target")!,
                reader.GetFieldValue<DateTimeOffset>(reader.GetOrdinal("created_at")), reader.GetFieldValue<DateTimeOffset>(reader.GetOrdinal("expires_at")),
                reader.IsDBNull(completed) ? null : reader.GetFieldValue<DateTimeOffset>(completed), result, error),
                reader.GetBoolean(reader.GetOrdinal("administrator"))));
        }
        return rows;

        T? Json<T>(string name) where T : class
        {
            var ordinal = reader.GetOrdinal(name);
            return reader.IsDBNull(ordinal) ? null : JsonSerializer.Deserialize<T>(reader.GetString(ordinal), AiText.Wire);
        }
    }

    private Task<AiActionView> NormalizeAsync(NpgsqlTransaction transaction, Actor actor, Stored stored, bool english, CancellationToken ct)
    {
        var view = stored.View;
        if (view.Status == "PENDING" && stored.Administrator != actor.Administrator)
            return FinishAsync(transaction, view, "CANCELLED", null, Reject("aiActionService.message", english), ct);
        if (view.Status == "PENDING" && clock.GetUtcNow() >= view.ExpiresAt)
            return FinishAsync(transaction, view, "EXPIRED", null, Reject("aiActionService.message7", english), ct);
        return Task.FromResult(view);
    }

    private async Task<AiActionView> FinishAsync(NpgsqlTransaction transaction, AiActionView view, string status,
        ReservationResponse? result, AiActionRejected? error, CancellationToken ct)
    {
        var now = clock.GetUtcNow();
        await using var update = Command(transaction, """
            UPDATE ai_actions SET status=$2,completed_at=$3,result=NULLIF($4,'')::jsonb,error=NULLIF($5,'')::jsonb
            WHERE action_id=$1 AND status='PENDING' RETURNING completed_at
            """, view.Id, status, now, result is null ? "" : JsonSerializer.Serialize(result, AiText.Wire), error is null ? "" : Encode(error));
        if (await update.ExecuteScalarAsync(ct) is not DateTime completed) throw new InvalidOperationException("Could not save action receipt.");
        return view with { Status = status, CompletedAt = completed, Result = result, Error = error?.Error };
    }

    private static NpgsqlCommand Command(NpgsqlTransaction transaction, string sql, params object[] args)
    {
        var command = new NpgsqlCommand(sql, transaction.Connection, transaction);
        foreach (var value in args) command.Parameters.Add(new NpgsqlParameter { Value = value });
        return command;
    }

    private static string Encode(AiActionRejected failure)
    {
        var error = failure.Error;
        return JsonSerializer.Serialize(new StoredError(error.Code, error.Message, error.Reason, error.Details,
            failure.Template, failure.English == true ? error.Message : null, failure.English == false ? error.Message : null), AiText.Wire);
    }

    private static string Localized(StoredError error, bool english)
    {
        if (error.Reason is "RESERVATION_TOO_SHORT" or "RESERVATION_TOO_LONG")
        {
            var tooShort = error.Reason == "RESERVATION_TOO_SHORT";
            if (error.Details?.GetValueOrDefault(tooShort ? "minMinutes" : "maxMinutes") is JsonElement value && value.TryGetInt32(out var minutes))
                return tooShort
                    ? (english ? $"A reservation must be at least {minutes} minutes long." : $"预约时长不得少于 {minutes} 分钟")
                    : (english ? $"A reservation cannot exceed {minutes / 60} hours." : $"单次预约时长不得超过 {minutes / 60} 小时");
        }
        return (english ? error.EnglishMessage : error.ChineseMessage)
            ?? (error.TemplateId is { } key ? AiText.FindMessage(english, key) : AiText.FindMessage(english, "error." + error.Code))
            ?? error.Message;
    }

    private static AiActionRejected Reject(string key, bool english, string code = "A0400") =>
        new(new(code, AiText.Message(english, key)), key);

    private static void RequireLogin(Actor actor, bool english)
    {
        if (actor.LoginError is { } code) throw new AiActionRejected(AiActionError.From(ApiResult<object>.AuthFailure(code, english)));
    }

    private static void CheckBusiness(ApiResult<ReservationResponse> result, bool english)
    {
        if (result.Code != "00000") throw new AiActionRejected(AiActionError.From(result), english: english);
    }

    private void RequireEnabled()
    {
        if (!settings.Enabled) throw new AiFailure("C0002", "aiActionService.message8");
    }
}
