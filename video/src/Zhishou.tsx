import React from 'react';
import {Deck} from './Deck';
import {SLIDES} from './scenes';

export const Zhishou: React.FC = () => (
  <Deck slides={SLIDES} accent="#2F6BE0" imgDir="img" imgPhoneDir="img_phone" brand="知守" />
);
