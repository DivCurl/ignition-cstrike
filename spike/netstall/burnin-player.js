// Copyright (C) 2026 Mike Dillmann (DivCurl)
// GNU General Public License v3 or later, with an additional permission for the Half-Life SDK's game libraries; see LICENSE and LICENSE-EXCEPTION.
//
// The burn-in test's player between fights, evaluated once in the play page (burnin.sh) beside
// twitch.js: every 10 s it buys what a player would at a round's start (armor, a rifle, ammunition,
// a grenade; the game ignores a buy outside the buy zone or its time, and what the money doesn't
// cover), and after a change of map it picks its team and class again, as a player at the menu.
// TEAM is set by the caller (1 or 2).
(function () {
  if (window.__burnPlayer) return 'already';
  var P = window.__burnPlayer = { buys: 0, rejoins: 0, map: '' };
  var rifle = TEAM === 1 ? 'ak47' : 'm4a1';
  P.timer = setInterval(function () {
    if (!window.hl || hl.quit || typeof match === 'undefined' || !match.inLevel) return;
    if (hl.map && hl.map !== P.map) {
      if (P.map) {
        P.rejoins++;
        hl.cmd('jointeam ' + TEAM);
        setTimeout(function () { hl.cmd('joinclass 5'); }, 1000);
      }
      P.map = hl.map;
      return;
    }
    hl.cmd('vesthelm; ' + rifle + '; primammo; secammo; hegren');
    P.buys++;
  }, 10000);
  return 'playing ' + rifle;
})()
