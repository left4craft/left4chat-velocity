package me.sisko.left4chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PlayerNamesTest {

  @Test
  void readsMojangsAnswer() throws IOException {
    assertEquals(new PlayerNames.Found(UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5"), "Notch", true),
        PlayerNames.parse("{\"id\" : \"069a79f444e94726a5befca90e38aaf5\", \"name\" : \"Notch\"}"));
    assertThrows(IOException.class, () -> PlayerNames.parse("<html>"));
    assertThrows(IOException.class, () -> PlayerNames.parse("{\"id\":\"1\",\"name\":\"Notch\"}"));
  }
}
