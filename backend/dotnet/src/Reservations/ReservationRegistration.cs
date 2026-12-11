namespace LibSeat.Api;

internal static class ReservationRegistration
{
    internal static void AddLibSeatReservations(this IServiceCollection services, IConfiguration configuration)
    {
        services.AddScoped<ReservationService>();
        if (configuration.GetValue("Reservations:ExpiryEnabled", true) || configuration.GetValue("Waitlists:ExpiryEnabled", true))
        {
            services.AddHostedService<ReservationExpiryWorker>();
        }
    }
}
