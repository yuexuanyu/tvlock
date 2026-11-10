import React from 'react';
import {Deck} from './Deck';
import {SLIDES} from './scenesQingji';

export const Qingji: React.FC = () => (
  <Deck slides={SLIDES} accent="#19A974" imgDir="img2" imgPhoneDir="img2_phone" brand="轻记" />
);
