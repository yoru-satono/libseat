FROM mcr.microsoft.com/dotnet/sdk:10.0 AS build
WORKDIR /src
COPY global.json .
COPY backend/LibSeat.Api.csproj backend/
RUN dotnet restore backend/LibSeat.Api.csproj
COPY backend/ backend/
RUN dotnet publish backend/LibSeat.Api.csproj -c Release --no-restore -o /release

FROM mcr.microsoft.com/dotnet/aspnet:10.0
WORKDIR /app
COPY --from=build /release .
USER $APP_UID
EXPOSE 8080
ENTRYPOINT ["dotnet", "LibSeat.Api.dll"]
