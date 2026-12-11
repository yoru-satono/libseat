namespace LibSeat.Api;

public sealed record PageResult<T>(IReadOnlyList<T> Items, long Total, int Page, int PageSize, long TotalPages);
