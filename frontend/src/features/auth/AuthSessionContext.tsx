import {
  createContext,
  type ReactNode,
  useCallback,
  useContext,
  useEffect,
  useMemo,
  useState,
} from 'react';

import { unregisterNativePushToken } from '@/features/pushNotifications/nativePushBridge';
import { syncAnalyticsUser } from '@/shared/analytics/analyticsClient';
import {
  AuthApiError,
  isUnauthorizedAuthApiError,
} from '@/shared/auth/AuthApiError';
import { subscribeToAuthenticationExpired } from '@/shared/auth/authenticatedFetch';
import {
  clearAuthTokens,
  readAccessToken,
  readRefreshToken,
  storeAuthTokens,
} from '@/shared/auth/authTokenStorage';
import type { AuthTokens } from '@/shared/auth/authTokensType';
import { readMemberIdFromAccessToken } from '@/shared/auth/readMemberIdFromAccessToken';
import { refreshAuthTokensOnce } from '@/shared/auth/refreshAuthTokens';

import { deleteCurrentMember } from './api/deleteCurrentMember';
import { getAccountDeletionReauthenticationUrl } from './api/getAccountDeletionReauthenticationUrl';
import { getCurrentMember } from './api/getCurrentMember';
import { logoutAuthSession } from './api/logoutAuthSession';
import {
  updateCurrentMember,
  type UpdateCurrentMemberInput,
} from './api/updateCurrentMember';
import type { AuthMember } from './authMemberType';

type AuthStatus = 'loading' | 'guest' | 'authenticated' | 'error';

interface AuthSessionValue {
  status: AuthStatus;
  member: AuthMember | null;
  memberId: string | null;
  errorMessage: string | null;
  authenticate: (tokens: AuthTokens) => Promise<void>;
  updateProfile: (input: UpdateCurrentMemberInput) => Promise<void>;
  deleteAccount: () => Promise<AccountDeletionResult>;
  completeAccountDeletion: () => void;
  logout: () => void;
  retry: () => void;
}

export type AccountDeletionResult =
  | { status: 'deleted' }
  | { status: 'reauthentication-required'; authorizationUrl: string };

const INVALID_OAUTH_STATE_CODE = 'AUE03';

interface AuthState {
  status: AuthStatus;
  member: AuthMember | null;
  memberId: string | null;
  errorMessage: string | null;
}

const GUEST_STATE: AuthState = {
  status: 'guest',
  member: null,
  memberId: null,
  errorMessage: null,
};

function createAuthenticatedState(
  member: AuthMember,
  accessToken: string,
): AuthState {
  return {
    status: 'authenticated',
    member,
    memberId: readMemberIdFromAccessToken(accessToken),
    errorMessage: null,
  };
}

const AuthSessionContext = createContext<AuthSessionValue | null>(null);

function isAbortError(error: unknown): boolean {
  return error instanceof DOMException && error.name === 'AbortError';
}

export interface AuthSessionProviderProps {
  children: ReactNode;
  initialAccessToken?: string | null;
}

export function AuthSessionProvider({
  children,
  initialAccessToken,
}: AuthSessionProviderProps) {
  const readSessionAccessToken = useCallback(
    () =>
      initialAccessToken === undefined ? readAccessToken() : initialAccessToken,
    [initialAccessToken],
  );
  const [state, setState] = useState<AuthState>(() =>
    readSessionAccessToken() ||
    (initialAccessToken === undefined && readRefreshToken())
      ? { status: 'loading', member: null, memberId: null, errorMessage: null }
      : GUEST_STATE,
  );

  const restoreSession = useCallback(
    async (signal?: AbortSignal) => {
      let accessToken = readSessionAccessToken();
      const refreshToken =
        initialAccessToken === undefined ? readRefreshToken() : null;

      if (!accessToken && !refreshToken) {
        setState(GUEST_STATE);
        return;
      }

      setState({
        status: 'loading',
        member: null,
        memberId: null,
        errorMessage: null,
      });

      try {
        if (accessToken) {
          try {
            const member = await getCurrentMember(accessToken, signal);

            setState(createAuthenticatedState(member, accessToken));
            return;
          } catch (error) {
            if (isAbortError(error)) {
              return;
            }

            if (!isUnauthorizedAuthApiError(error)) {
              throw error;
            }
          }
        }

        if (!refreshToken) {
          clearAuthTokens();
          setState(GUEST_STATE);
          return;
        }

        let refreshedTokens: AuthTokens;

        try {
          refreshedTokens = await refreshAuthTokensOnce(refreshToken);
        } catch (error) {
          if (signal?.aborted) {
            return;
          }

          if (isUnauthorizedAuthApiError(error)) {
            clearAuthTokens();
            setState(GUEST_STATE);
            return;
          }

          throw error;
        }

        if (signal?.aborted) {
          return;
        }

        const currentRefreshToken = readRefreshToken();

        if (
          currentRefreshToken !== refreshToken &&
          currentRefreshToken !== refreshedTokens.refreshToken
        ) {
          return;
        }

        storeAuthTokens(refreshedTokens);
        accessToken = refreshedTokens.accessToken;

        const member = await getCurrentMember(accessToken, signal);
        setState(createAuthenticatedState(member, accessToken));
      } catch (error) {
        if (isAbortError(error)) {
          return;
        }

        if (isUnauthorizedAuthApiError(error)) {
          clearAuthTokens();
          setState(GUEST_STATE);
          return;
        }

        setState({
          status: 'error',
          member: null,
          memberId: null,
          errorMessage:
            error instanceof Error
              ? error.message
              : '로그인 상태를 확인하지 못했습니다.',
        });
      }
    },
    [initialAccessToken, readSessionAccessToken],
  );

  useEffect(() => {
    const controller = new AbortController();

    void restoreSession(controller.signal);

    return () => {
      controller.abort();
    };
  }, [restoreSession]);

  useEffect(
    () =>
      subscribeToAuthenticationExpired(() => {
        setState(GUEST_STATE);
      }),
    [],
  );

  useEffect(() => {
    if (state.status === 'authenticated') {
      syncAnalyticsUser(state.memberId);
      return;
    }

    if (state.status === 'guest') {
      syncAnalyticsUser(null);
    }
  }, [state.memberId, state.status]);

  const authenticate = useCallback(async (tokens: AuthTokens) => {
    const accessToken = tokens.accessToken.trim();
    const refreshToken = tokens.refreshToken.trim();

    if (!accessToken || !refreshToken) {
      throw new Error('로그인 토큰 정보가 올바르지 않습니다.');
    }

    setState({
      status: 'loading',
      member: null,
      memberId: null,
      errorMessage: null,
    });

    try {
      const member = await getCurrentMember(accessToken);

      storeAuthTokens({ accessToken, refreshToken });
      setState(createAuthenticatedState(member, accessToken));
    } catch (error) {
      clearAuthTokens();
      setState({
        status: 'error',
        member: null,
        memberId: null,
        errorMessage:
          error instanceof Error ? error.message : '로그인에 실패했습니다.',
      });
      throw error;
    }
  }, []);

  const updateProfile = useCallback(async (input: UpdateCurrentMemberInput) => {
    const updatedMember = await updateCurrentMember(input);

    setState((currentState) => ({
      status: 'authenticated',
      member: {
        ...updatedMember,
        name: updatedMember.name ?? currentState.member?.name ?? null,
      },
      memberId: currentState.memberId,
      errorMessage: null,
    }));
  }, []);

  const completeAccountDeletion = useCallback(() => {
    clearAuthTokens();
    setState(GUEST_STATE);
  }, []);

  const deleteAccount = useCallback(async () => {
    try {
      await deleteCurrentMember();
    } catch (error) {
      if (
        error instanceof AuthApiError &&
        error.code === INVALID_OAUTH_STATE_CODE
      ) {
        return {
          status: 'reauthentication-required' as const,
          authorizationUrl: await getAccountDeletionReauthenticationUrl(),
        };
      }

      throw error;
    }

    completeAccountDeletion();

    return { status: 'deleted' as const };
  }, [completeAccountDeletion]);

  const logout = useCallback(() => {
    const refreshToken = readRefreshToken();

    // access token을 지우기 전에 보내야 이 기기로 이전 계정의 푸시가 가지 않는다.
    void unregisterNativePushToken().catch(() => undefined);
    clearAuthTokens();
    setState(GUEST_STATE);

    if (refreshToken) {
      void logoutAuthSession(refreshToken).catch(() => undefined);
    }
  }, []);

  const retry = useCallback(() => {
    void restoreSession();
  }, [restoreSession]);

  const value = useMemo<AuthSessionValue>(
    () => ({
      ...state,
      authenticate,
      completeAccountDeletion,
      updateProfile,
      deleteAccount,
      logout,
      retry,
    }),
    [
      authenticate,
      completeAccountDeletion,
      deleteAccount,
      logout,
      retry,
      state,
      updateProfile,
    ],
  );

  return (
    <AuthSessionContext.Provider value={value}>
      {children}
    </AuthSessionContext.Provider>
  );
}

export function useAuthSession(): AuthSessionValue {
  const value = useContext(AuthSessionContext);

  if (!value) {
    throw new Error(
      'useAuthSession은 AuthSessionProvider 안에서 사용해야 합니다.',
    );
  }

  return value;
}
