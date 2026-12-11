import http from './http'
import type { ApiResponse, PageResult, Seat, SeatArea } from '@/types/api'

export interface SeatFilter {
  availableOnly?: boolean
  libraryId?: string
  floor?: number
  area?: SeatArea
  hasComputer?: boolean
  hasPower?: boolean
  hasWindow?: boolean
  date?: string
  startTime?: string
  endTime?: string
  page?: number
  pageSize?: number
}

export const seatsApi = {
  list(filter: SeatFilter = {}) {
    return http.get<ApiResponse<PageResult<Seat>>>('/seats', { params: filter })
  },
  adminList(params: { libraryId?: string; status?: string; page?: number; pageSize?: number }) {
    return http.get<ApiResponse<PageResult<Seat>>>('/admin/seats', { params })
  },
  create(data: { libraryId: string; seatNo: string; floor: number; area: SeatArea; hasComputer?: boolean; hasPower?: boolean; hasWindow?: boolean }) {
    return http.post<ApiResponse<Seat>>('/seats', data)
  },
  update(id: string, data: Partial<Seat>) { return http.put<ApiResponse<Seat>>(`/seats/${id}`, data) },
  remove(id: string) { return http.delete<ApiResponse<null>>(`/seats/${id}`) },
  qrToken(id: string) { return http.get<ApiResponse<{ qrToken: string }>>(`/admin/seats/${id}/qr-token`) },
  get(seatId: string) {
    return http.get<ApiResponse<Seat>>(`/seats/${seatId}`)
  },
}
