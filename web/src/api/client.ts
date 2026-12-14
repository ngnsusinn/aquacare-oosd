import {
  Configuration,
  AiRagApi,
  CommerceOpsApi,
  FeedingVisionApi,
  IdentityApi,
  IotDeviceApi,
  NotificationApi,
  PondConfigApi,
} from './generated';

import { env } from '../config/env';

export const apiConfiguration = new Configuration({
  basePath: `${env.kongBaseUrl}/api/v1`,
});

export const api = Object.freeze({
  identity: new IdentityApi(apiConfiguration),

  pondConfig: new PondConfigApi(apiConfiguration),

  iotDevice: new IotDeviceApi(apiConfiguration),

  commerceOps: new CommerceOpsApi(apiConfiguration),

  notification: new NotificationApi(apiConfiguration),

  feedingVision: new FeedingVisionApi(apiConfiguration),

  aiRag: new AiRagApi(apiConfiguration),
});