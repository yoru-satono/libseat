FROM mcr.microsoft.com/dotnet/sdk:10.0 AS build
WORKDIR /src
COPY global.json .
COPY backend/dotnet/LibSeat.Api.csproj .
RUN dotnet restore LibSeat.Api.csproj
COPY backend/dotnet/ .
RUN dotnet publish LibSeat.Api.csproj -c Release --no-restore -o /release

FROM mcr.microsoft.com/dotnet/aspnet:10.0
WORKDIR /app
COPY --from=build /release .
USER $APP_UID
EXPOSE 8080
ENTRYPOINT ["dotnet", "LibSeat.Api.dll"]
