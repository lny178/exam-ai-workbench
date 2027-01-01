import type { LoginDTO, LoginResponse, RegisterDTO } from './types';
import { post } from '@/utils/request';

export const login = (data: LoginDTO) => post<LoginResponse>('/auth/login', data).json();

// 注册账号
export const register = (data: RegisterDTO) => post('/auth/register', data).json();
