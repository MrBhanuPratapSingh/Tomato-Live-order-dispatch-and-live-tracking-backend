import axios from 'axios';

export const API_BASE_URL =
  import.meta.env.VITE_API_BASE_URL || 'http://localhost:8080';

let tokenGetter = () => null;
let unauthorizedHandler = null;

export function configureApiAuth({ getToken, onUnauthorized }) {
  tokenGetter = typeof getToken === 'function' ? getToken : () => null;
  unauthorizedHandler = typeof onUnauthorized === 'function' ? onUnauthorized : null;
}

export const apiClient = axios.create({
  baseURL: API_BASE_URL,
  timeout: 5000,
  headers: {
    'Content-Type': 'application/json',
  },
});

apiClient.interceptors.request.use((config) => {
  const token = tokenGetter();
  if (token) {
    config.headers = config.headers || {};
    config.headers.Authorization = `Bearer ${token}`;
  }
  return config;
});

apiClient.interceptors.response.use(
  (response) => response,
  (error) => {
    const status = error?.response?.status;
    const url = error?.config?.url || '';
    if (status === 401 && !url.includes('/api/auth/login') && unauthorizedHandler) {
      unauthorizedHandler('Your session has expired. Please sign in again.');
    }
    return Promise.reject(error);
  }
);
