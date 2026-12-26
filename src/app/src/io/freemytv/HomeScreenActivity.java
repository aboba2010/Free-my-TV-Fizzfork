package io.freemytv;

/**
 * The visible home screen on TCL's Android 14 (see HomeActivity#relayHome): the HOME-role HomeActivity only relays to
 * this activity, which runs in a task of its own above the app just left. Its window is see-through (FreeMyTV.HomeKeepApps)
 * so that app is only paused, not stopped, and keeps playing behind the home screen; the clock slab's mini player then
 * controls it there. Everywhere else HomeActivity itself is the home screen.
 */
public class HomeScreenActivity extends HomeActivity {
}
