#include "pendant_ui.h"

void host_save(const char *path);

int main(void)
{
    orbital_ui_start();
    orbital_ui_set_time(1798886400u, 0);
    orbital_ui_set_status("Orbital", "Ready");
    orbital_ui_set_battery(87, 0);
    host_save("home.ppm");
    orbital_ui_set_user_caption("What time is it?");
    orbital_ui_set_reply_caption("It is noon.");
    host_save("captions.ppm");
    orbital_ui_show_notification(7, "Messages\nMeet at the door");
    host_save("notifications.ppm");
    orbital_ui_set_media(1, 40, 48, 180, "Night Drive\nOrbital Radio");
    host_save("music.ppm");
    orbital_ui_on_gesture(0x04);
    host_save("apps.ppm");
    orbital_ui_on_gesture(0x01);
    orbital_ui_show_approval(1, "Send this message?\nTo the contact: On my way");
    host_save("approval.ppm");
    return 0;
}
