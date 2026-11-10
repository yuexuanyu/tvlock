import React from 'react';
import {Composition} from 'remotion';
import {Zhishou} from './Zhishou';
import {Qingji} from './Qingji';
import {CartoonDeck} from './CartoonDeck';
import {SLIDES as ZS} from './scenes';
import {FPS, TOTAL_FRAMES} from './scenes';
import {TOTAL_FRAMES as Q_TOTAL_FRAMES} from './scenesQingji';

const ZhishouCartoon: React.FC = () => (
  <CartoonDeck slides={ZS} brand="知守" imgDir="img" imgPhoneDir="img_phone" />
);

export const RemotionRoot: React.FC = () => (
  <>
    <Composition
      id="Zhishou"
      component={Zhishou}
      durationInFrames={TOTAL_FRAMES}
      fps={FPS}
      width={1920}
      height={1080}
    />
    <Composition
      id="ZhishouCartoon"
      component={ZhishouCartoon}
      durationInFrames={TOTAL_FRAMES}
      fps={FPS}
      width={1920}
      height={1080}
    />
    <Composition
      id="Qingji"
      component={Qingji}
      durationInFrames={Q_TOTAL_FRAMES}
      fps={FPS}
      width={1920}
      height={1080}
    />
  </>
);
